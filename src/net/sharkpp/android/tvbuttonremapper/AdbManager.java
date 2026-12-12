package net.sharkpp.android.tvbuttonremapper;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import net.sharkpp.android.tvbuttonremapper.adb.AdbConnection;
import net.sharkpp.android.tvbuttonremapper.adb.AdbKey;
import net.sharkpp.android.tvbuttonremapper.adb.InputEventParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 自己 ADB 接続（127.0.0.1:5555）の管理シングルトン。
 * - 接続ループ（失敗時は指数バックオフで再接続）
 * - 接続中は入力デバイスのバイナリストリーム（`cat /dev/input/eventN`）を
 *   常時開き、input_event レコードをパースしてスキャンコードイベントを
 *   配信する。監視対象は /proc/bus/input/devices から動的に探した
 *   候補ノードすべて（長時間待機後の起床で固定ノード event4 が消えたり
 *   番号が変わったりしてキーを見失う問題への対策）。全ストリームが
 *   終了したら接続ごと閉じ、再接続フローで張り直す
 * - シェルコマンドの非同期実行（execAsync）
 * コールバックは原則メインスレッドで呼ぶ（ScanListener は配信スレッドから
 * 直接呼ぶ場合があるので、UI 側は Handler で受けること）。
 */
public final class AdbManager {

    private static final String TAG = "ButtonRemap/ADB";
    public static final String HOST = "127.0.0.1";
    public static final int PORT = 5555;
    /** 従来の固定ノード。候補が取れない場合のフォールバック。 */
    public static final String INPUT_DEVICE = "/dev/input/event4";
    /** 同時に監視する入力ノード数の上限。 */
    private static final int MAX_INPUT_NODES = 8;
    /** 死んだ入力ストリームを開き直すまでの待ち。 */
    private static final long INPUT_REOPEN_DELAY_MS = 15_000;
    /** 候補ノードを再探索する間隔（後から現れたノードを拾うため）。 */
    private static final long INPUT_RESOLVE_INTERVAL_MS = 60_000;
    /** イベント履歴へ CONNECTED / DISCONNECTED を書く最小間隔（洪水対策）。 */
    private static final long CONN_LOG_INTERVAL_MS = 60_000;
    /** STREAM_DIED を同じノードについて書く最小間隔。 */
    private static final long STREAM_DIED_LOG_INTERVAL_MS = 5 * 60_000;
    /** これより短命なストリーム終了を「即死」として記録する。 */
    private static final long STREAM_INSTANT_DEATH_MS = 5_000;

    public enum State { DISCONNECTED, CONNECTING, CONNECTED }

    public interface StateListener {
        void onStateChanged(State state, String detail);
    }

    public interface ScanListener {
        void onScan(String scanCode, String keyName);
    }

    public interface ExecCallback {
        /** result はコマンド出力。未接続・失敗時は null。 */
        void onResult(String result);
    }

    public interface MarkedExecCallback {
        /** result はマーカー方式の実行結果。未接続時は null。 */
        void onResult(AdbConnection.ExecResult result);
    }

    private static AdbManager instance;

    public static synchronized AdbManager get(Context ctx) {
        if (instance == null) instance = new AdbManager(ctx.getApplicationContext());
        return instance;
    }

    private final Context appCtx;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<StateListener> stateListeners = new CopyOnWriteArrayList<>();
    private final List<ScanListener> scanListeners = new CopyOnWriteArrayList<>();
    private final ExecutorService execPool = Executors.newCachedThreadPool();

    private volatile State state = State.DISCONNECTED;
    private volatile String stateDetail = "";
    private volatile AdbConnection connection;
    private volatile boolean running = false;
    private Thread loopThread;
    /** 再接続待ちの打ち切り（画面ON時の kick）用。 */
    private final Object reconnectWaitLock = new Object();
    private boolean kickRequested = false;
    /** 待機中（画面OFF）の再接続間隔の現在値。0 は未使用。 */
    private volatile long standbySleepMs = 0;

    // ---- 入力ストリームの診断情報（実機切り分け用に UI から参照する） ----
    /** 現在開いている入力ノード（/dev/input/eventN）。 */
    private final Set<String> openNodes = ConcurrentHashMap.newKeySet();
    /** "未開始" / "稼働中" / "全ストリーム終了" など。 */
    private volatile String inputStatus = "未開始";
    /** 現在の接続で受信した入力バイト数の合計（接続のたびに 0 から）。 */
    private final AtomicLong inputBytes = new AtomicLong();
    /** パースできたキー押下イベントの累計（接続をまたいで累計）。 */
    private final AtomicLong inputEventCount = new AtomicLong();
    /** 最後に受信したスキャンコード（無ければ null）。 */
    private volatile String lastScanCode = null;
    /** 最後にデータを受けたストリームのパーサ（レコード長・先頭バイトの診断用）。 */
    private volatile InputEventParser lastParser;
    /** 最後に記録した候補ノード要約（変化したときだけ履歴に書く）。 */
    private volatile String lastNodeSummary = null;
    /** イベント履歴への接続記録の間引き用。 */
    private volatile long lastConnectedLogAt = 0;
    private volatile long lastDisconnectedLogAt = 0;
    /** ノードごとの STREAM_DIED 記録の間引き用。 */
    private final Map<String, Long> lastStreamDiedLogAt = new ConcurrentHashMap<>();

    private AdbManager(Context ctx) {
        this.appCtx = ctx;
    }

    public State state() {
        return state;
    }

    public String stateDetail() {
        return stateDetail;
    }

    public boolean isConnected() {
        return state == State.CONNECTED && connection != null && connection.isConnected();
    }

    public void addStateListener(StateListener l) {
        stateListeners.add(l);
    }

    public void removeStateListener(StateListener l) {
        stateListeners.remove(l);
    }

    public void addScanListener(ScanListener l) {
        scanListeners.add(l);
    }

    public void removeScanListener(ScanListener l) {
        scanListeners.remove(l);
    }

    private void setState(State s, String detail) {
        state = s;
        stateDetail = detail == null ? "" : detail;
        for (StateListener l : stateListeners) {
            final State fs = s;
            final String fd = stateDetail;
            mainHandler.post(() -> l.onStateChanged(fs, fd));
        }
    }

    /** 接続ループを開始する（多重起動安全）。 */
    public synchronized void start() {
        if (running) return;
        running = true;
        loopThread = new Thread(this::connectionLoop, "adb-loop");
        loopThread.setDaemon(true);
        loopThread.start();
    }

    /**
     * 画面ON（起床）時の即時復帰キック。
     * 待機中は再接続間隔を長く空けている（ReconnectPolicy 参照）ため、
     * 起床したら待ちを打ち切ってすぐ再接続させる。接続自体は張れている
     * のに入力ストリームが無い場合（待機中に消えたリモコンが戻った等）は
     * 接続ごと閉じて候補探索からやり直させる。健全に監視中なら何もしない。
     */
    public void kick() {
        if (!running) {
            start();
            return;
        }
        standbySleepMs = 0;
        synchronized (reconnectWaitLock) {
            kickRequested = true;
            reconnectWaitLock.notifyAll();
        }
        AdbConnection conn = connection;
        if (conn != null && conn.isConnected() && openNodes.isEmpty()) {
            Log.i(TAG, "kick: connected but no input stream; reconnecting");
            conn.close();
        }
    }

    /** 画面が点いているか。取れない場合は点いている扱い（短い間隔を保つ）。 */
    private boolean isScreenInteractive() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    appCtx.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Exception e) {
            return true;
        }
    }

    /**
     * 再接続までの待ち。interruptible なら kick() で打ち切れる
     * （許可待ちの長い間隔はダイアログ連発防止のため打ち切らない）。
     */
    private void waitReconnect(long sleepMs, boolean interruptible)
            throws InterruptedException {
        if (!interruptible) {
            Thread.sleep(sleepMs);
            return;
        }
        long deadline = System.currentTimeMillis() + sleepMs;
        synchronized (reconnectWaitLock) {
            while (!kickRequested) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) break;
                reconnectWaitLock.wait(remaining);
            }
            kickRequested = false;
        }
    }

    /** 許可待ち（公開鍵認証が必要だった）場合の再試行間隔の初期値と上限。 */
    private static final long AUTH_RETRY_INITIAL_MS = 2 * 60_000;
    private static final long AUTH_RETRY_MAX_MS = 10 * 60_000;
    /** 接続拒否（ポートが閉じている）がこの時間続いたら TCP モード解除の案内を出す。 */
    private static final long REFUSED_GUIDANCE_AFTER_MS = 60_000;

    private long authBackoffMs = AUTH_RETRY_INITIAL_MS;
    private long refusedSinceMs = 0;

    private void connectionLoop() {
        long backoffMs = ReconnectPolicy.NORMAL_INITIAL_MS;
        while (running) {
            AdbConnection conn = null;
            long sleepMs = backoffMs;
            boolean keepDetail = false;
            boolean authWait = false;
            synchronized (reconnectWaitLock) {
                // 前の接続中に来た kick を次の待ちに持ち越さない
                // （今回の試行中に来た kick は待ちを打ち切る）。
                kickRequested = false;
            }
            try {
                setState(State.CONNECTING, HOST + ":" + PORT + " へ接続中…");
                AdbKey key = AdbKeyStore.load(appCtx);
                conn = new AdbConnection(HOST, PORT, key, null);
                connection = conn;
                conn.connect();
                backoffMs = ReconnectPolicy.NORMAL_INITIAL_MS;
                authBackoffMs = AUTH_RETRY_INITIAL_MS;
                refusedSinceMs = 0;
                recordConnected();
                setState(State.CONNECTED, "接続済み: " + conn.deviceBanner());
                Log.i(TAG, "connected: " + conn.deviceBanner());
                inputBytes.set(0);
                openInputStreams(conn);
                scheduleInputResolve(conn);
                conn.awaitDisconnected();
                recordDisconnected();
                Log.i(TAG, "disconnected");
            } catch (Throwable e) {
                // Error 系も含めて捕捉し、ループ自体が静かに死なないようにする
                // （「一度切断されたらずっと未接続のまま」対策）。
                Log.w(TAG, "connect failed: " + e);
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    return;
                }
                if (conn != null && conn.authUsedPublicKey()) {
                    // TV 側に鍵が登録されていない（許可ダイアログ待ちのまま
                    // タイムアウトした等）。短い間隔で再試行すると、そのたびに
                    // 許可ダイアログが出てしまうため、間隔を段階的に空ける
                    // （2分 → 4分 → … → 最大10分。接続できたら初期値に戻る）。
                    recordAuthRequired();
                    authWait = true;
                    sleepMs = authBackoffMs;
                    authBackoffMs = Math.min(authBackoffMs * 2, AUTH_RETRY_MAX_MS);
                    backoffMs = ReconnectPolicy.NORMAL_INITIAL_MS;
                    keepDetail = true;
                    setState(State.DISCONNECTED,
                            "USBデバッグの許可待ち: ダイアログが出たら"
                                    + "「常に許可する」にチェックして許可してください"
                                    + "（再試行間隔 約" + (sleepMs / 60000) + "分）");
                } else if (e instanceof java.net.ConnectException) {
                    // ポートが閉じている = adbd が TCP モードでない。
                    // テレビの再起動や adbd の再起動で TCP モードが解除されると
                    // この状態になり、アプリ側からは再有効化できない。
                    long now = System.currentTimeMillis();
                    if (refusedSinceMs == 0) refusedSinceMs = now;
                    if (now - refusedSinceMs >= REFUSED_GUIDANCE_AFTER_MS) {
                        keepDetail = true;
                        setState(State.DISCONNECTED,
                                "接続できません: adbd が接続を受け付けていない"
                                        + "可能性があります（テレビの再起動など）。"
                                        + "開発者向けオプションの「ADBデバッグ」が"
                                        + " ON になっているか確認してください"
                                        + "（自動で再試行は続けます）");
                    } else {
                        setState(State.DISCONNECTED,
                                "接続失敗: " + e.getMessage());
                    }
                } else {
                    refusedSinceMs = 0;
                    setState(State.DISCONNECTED, "接続失敗: " + e.getMessage()
                            + "（adb tcpip 5555 と鍵許可を確認してください）");
                }
            } finally {
                openNodes.clear();
                if (conn != null) conn.close();
                if (connection == conn) connection = null;
            }
            if (!running) break;
            if (ReconnectPolicy.shouldUseStandbyBackoff(
                    isScreenInteractive(), authWait)) {
                // 画面が消えている間はキーも押されない。待機中に消えた
                // リモコンへの接続→即死を一晩繰り返さないよう間隔を
                // 段階的に空ける（画面ONの kick で即打ち切られる）。
                standbySleepMs = ReconnectPolicy.nextStandbyMs(standbySleepMs);
                sleepMs = standbySleepMs;
            } else if (!authWait) {
                standbySleepMs = 0;
            }
            if (!keepDetail) {
                setState(State.DISCONNECTED, "再接続待ち (" + (sleepMs / 1000) + "秒)…");
            }
            try {
                waitReconnect(sleepMs, !authWait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            // 上限は短めにする: 入力デバイス（リモコン）がスリープから
            // 戻った直後の再接続が遅れると、その間のキー押下を取りこぼす
            backoffMs = ReconnectPolicy.nextNormalMs(backoffMs);
        }
        setState(State.DISCONNECTED, "停止中");
    }

    // ---- 接続統計（プロセスが終了させられても残るよう永続化する） ----

    private static final String STATS_PREFS = "conn_stats";

    private android.content.SharedPreferences statsPrefs() {
        return appCtx.getSharedPreferences(STATS_PREFS, Context.MODE_PRIVATE);
    }

    /** サービスの開始回数を数える（RemapService.onCreate から呼ぶ）。 */
    public static void recordServiceStart(Context ctx) {
        android.content.SharedPreferences p =
                ctx.getSharedPreferences(STATS_PREFS, Context.MODE_PRIVATE);
        p.edit().putLong("service_starts", p.getLong("service_starts", 0) + 1)
                .putLong("last_service_start_at", System.currentTimeMillis())
                .apply();
    }

    private void recordConnected() {
        android.content.SharedPreferences p = statsPrefs();
        p.edit().putLong("connects", p.getLong("connects", 0) + 1)
                .putLong("last_connected_at", System.currentTimeMillis())
                .apply();
        // フラッピング時に履歴が CONNECTED/DISCONNECTED で埋まって
        // 肝心の記録が流れないよう、履歴への記録だけ間引く
        // （統計カウンタは毎回数える）。
        long now = System.currentTimeMillis();
        if (now - lastConnectedLogAt >= CONN_LOG_INTERVAL_MS) {
            lastConnectedLogAt = now;
            EventLog.record(appCtx, "CONNECTED");
        }
    }

    private void recordDisconnected() {
        android.content.SharedPreferences p = statsPrefs();
        p.edit().putLong("disconnects", p.getLong("disconnects", 0) + 1)
                .putLong("last_disconnected_at", System.currentTimeMillis())
                .apply();
        long now = System.currentTimeMillis();
        if (now - lastDisconnectedLogAt >= CONN_LOG_INTERVAL_MS) {
            lastDisconnectedLogAt = now;
            EventLog.record(appCtx, "DISCONNECTED");
        }
    }

    private void recordAuthRequired() {
        statsPrefs().edit()
                .putLong("last_auth_required_at", System.currentTimeMillis())
                .apply();
        EventLog.record(appCtx, "AUTH_REQUIRED");
    }

    /** デバッグ表示用の接続統計テキスト。 */
    public String debugStatsText() {
        android.content.SharedPreferences p = statsPrefs();
        StringBuilder sb = new StringBuilder();
        sb.append("サービス開始 ").append(p.getLong("service_starts", 0)).append(" 回");
        sb.append(" / 接続 ").append(p.getLong("connects", 0)).append(" 回");
        sb.append(" / 切断 ").append(p.getLong("disconnects", 0)).append(" 回");
        sb.append("\n最終サービス開始: ").append(fmtTime(p.getLong("last_service_start_at", 0)));
        sb.append("\n最終接続: ").append(fmtTime(p.getLong("last_connected_at", 0)));
        sb.append("\n最終切断: ").append(fmtTime(p.getLong("last_disconnected_at", 0)));
        sb.append("\n最終の許可待ち: ").append(fmtTime(p.getLong("last_auth_required_at", 0)));
        return sb.toString();
    }

    private static String fmtTime(long epochMs) {
        if (epochMs <= 0) return "（無し）";
        return new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.JAPAN)
                .format(new java.util.Date(epochMs));
    }

    // ---- 入力ストリーム ----

    /**
     * 候補ノードを探索して入力ストリームを開く（接続直後と定期再探索で使う）。
     * 既に開いているノードはそのままにし、新しく見つかった候補だけ追加で開く。
     */
    private void openInputStreams(final AdbConnection conn) {
        List<InputDevices.Candidate> candidates = resolveCandidates(conn);
        for (InputDevices.Candidate c : candidates) {
            if (openNodes.size() >= MAX_INPUT_NODES) break;
            if (openNodes.contains(c.node)) continue;
            openInputStream(conn, c.node);
        }
        updateInputStatus();
        if (openNodes.isEmpty()) {
            // 候補が1つも開けない場合は接続ごと閉じて再接続フローに乗せる
            // （候補の再探索からやり直す）。
            inputStatus = "開始失敗（入力ストリームを開けませんでした）→ 再接続します";
            Log.w(TAG, "no input stream could be opened; closing connection to retry");
            if (connection == conn) conn.close();
        }
    }

    /** /proc/bus/input/devices から候補ノードを探す。取れなければ固定ノードのみ。 */
    private List<InputDevices.Candidate> resolveCandidates(AdbConnection conn) {
        String out = conn.execAndWait("cat /proc/bus/input/devices", 10000);
        List<InputDevices.Candidate> candidates = InputDevices.parseCandidates(out);
        if (candidates.isEmpty()) {
            candidates = new ArrayList<>();
            candidates.add(new InputDevices.Candidate(INPUT_DEVICE, ""));
        }
        String summary = InputDevices.summarize(candidates);
        if (!summary.equals(lastNodeSummary)) {
            lastNodeSummary = summary;
            EventLog.record(appCtx, "INPUT_NODES " + summary);
            Log.i(TAG, "input candidates: " + summary);
        }
        return candidates;
    }

    /** 接続が続く間、候補ノードの再探索を繰り返す（後から現れたノードを拾う）。 */
    private void scheduleInputResolve(final AdbConnection conn) {
        mainHandler.postDelayed(() -> {
            if (connection != conn || !conn.isConnected()) return;
            execPool.execute(() -> {
                if (connection == conn && conn.isConnected()) {
                    openInputStreams(conn);
                }
            });
            scheduleInputResolve(conn);
        }, INPUT_RESOLVE_INTERVAL_MS);
    }

    /**
     * 入力デバイスのバイナリストリームを1本開く。
     * v2.3 までは `getevent -l` のテキスト出力を使っていたが、PTY のない
     * shell: ストリームでは getevent の標準出力がブロックバッファリング
     * され実機でイベントが届かなかったため、`cat` で生レコードを読む方式に
     * 変更した（詳細は InputEventParser のコメント参照）。
     * ストリームが終了したら、他のストリームが残っていれば少し待って
     * 開き直し、全滅したら接続ごと閉じて再接続フローに乗せる。
     */
    private boolean openInputStream(final AdbConnection conn, final String node) {
        final InputEventParser parser = new InputEventParser();
        final long openedAt = System.currentTimeMillis();
        final AtomicLong streamBytes = new AtomicLong();
        final byte[] head = new byte[160];
        final int[] headLen = {0};
        AdbConnection.Stream st = conn.openStream(
                "shell:cat " + node,
                new AdbConnection.StreamListener() {
                    @Override
                    public void onData(byte[] data, int off, int len) {
                        streamBytes.addAndGet(len);
                        inputBytes.addAndGet(len);
                        synchronized (head) {
                            int copy = Math.min(len, head.length - headLen[0]);
                            if (copy > 0) {
                                System.arraycopy(data, off, head, headLen[0], copy);
                                headLen[0] += copy;
                            }
                        }
                        lastParser = parser;
                        parser.feed(data, off, len, (scan, keyCode) -> {
                            lastScanCode = scan;
                            inputEventCount.incrementAndGet();
                            for (ScanListener l : scanListeners) {
                                try {
                                    l.onScan(scan, keyCode);
                                } catch (Exception e) {
                                    Log.w(TAG, "scan listener error", e);
                                }
                            }
                        });
                    }

                    @Override
                    public void onClose() {
                        openNodes.remove(node);
                        long lifeMs = System.currentTimeMillis() - openedAt;
                        Log.i(TAG, "input stream closed: " + node
                                + " life=" + lifeMs + "ms bytes=" + streamBytes.get());
                        if (lifeMs < STREAM_INSTANT_DEATH_MS) {
                            recordStreamDied(node, lifeMs, streamBytes.get(),
                                    head, headLen[0]);
                        }
                        updateInputStatus();
                        if (connection != conn) return;
                        if (openNodes.isEmpty()) {
                            // 全滅: 接続ごと閉じて再接続＋候補再探索に乗せる
                            inputStatus = "全ストリーム終了 → 再接続します";
                            conn.close();
                        } else {
                            // ノードが戻ってくるかもしれないので少し待って開き直す
                            mainHandler.postDelayed(() -> {
                                if (connection == conn && conn.isConnected()
                                        && !openNodes.contains(node)) {
                                    execPool.execute(() -> {
                                        if (connection == conn && conn.isConnected()) {
                                            openInputStream(conn, node);
                                            updateInputStatus();
                                        }
                                    });
                                }
                            }, INPUT_REOPEN_DELAY_MS);
                        }
                    }
                }, 10000);
        if (st == null) {
            Log.w(TAG, "failed to open input stream: " + node);
            recordStreamDied(node, 0, 0, head, 0);
            return false;
        }
        openNodes.add(node);
        updateInputStatus();
        return true;
    }

    /** 即死したストリームの記録（cat のエラーメッセージが取れれば添える）。 */
    private void recordStreamDied(String node, long lifeMs, long bytes,
                                  byte[] head, int headLen) {
        long now = System.currentTimeMillis();
        Long last = lastStreamDiedLogAt.get(node);
        if (last != null && now - last < STREAM_DIED_LOG_INTERVAL_MS) return;
        lastStreamDiedLogAt.put(node, now);
        StringBuilder sb = new StringBuilder();
        sb.append("STREAM_DIED ").append(node.substring("/dev/input/".length()));
        sb.append(" life=").append(lifeMs).append("ms bytes=").append(bytes);
        if (headLen > 0) {
            // cat のエラー（"No such file or directory" 等）はテキストで
            // 流れてくる。読める文字だけ拾って添える。
            StringBuilder text = new StringBuilder();
            synchronized (head) {
                for (int i = 0; i < headLen; i++) {
                    int b = head[i] & 0xff;
                    text.append(b >= 0x20 && b < 0x7f ? (char) b : '.');
                }
            }
            String snippet = text.toString().trim();
            if (!snippet.isEmpty()) sb.append(" head=").append(snippet);
        }
        EventLog.record(appCtx, sb.toString());
    }

    private void updateInputStatus() {
        if (openNodes.isEmpty()) {
            if (!"未開始".equals(inputStatus)) {
                inputStatus = "停止中（開いている入力ストリームなし）";
            }
            return;
        }
        List<String> names = new ArrayList<>();
        for (String node : openNodes) {
            names.add(node.substring("/dev/input/".length()));
        }
        java.util.Collections.sort(names);
        StringBuilder sb = new StringBuilder("稼働中 (");
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(names.get(i));
        }
        inputStatus = sb.append(')').toString();
    }

    // ---- 診断情報（UI 表示用） ----

    public String inputStatus() {
        return inputStatus;
    }

    public long inputBytes() {
        return inputBytes.get();
    }

    public long inputEventCount() {
        return inputEventCount.get();
    }

    public String lastScanCode() {
        return lastScanCode;
    }

    /** メイン画面・学習画面にそのまま出せる診断テキスト。 */
    public String inputDiagnosticsText() {
        StringBuilder sb = new StringBuilder();
        sb.append("入力ストリーム: ").append(inputStatus);
        sb.append(" / 受信 ").append(inputBytes.get()).append(" バイト");
        sb.append(" / 検出 ").append(inputEventCount.get()).append(" 件");
        sb.append("\n最終スキャン: ")
                .append(lastScanCode == null ? "（まだ無し）" : lastScanCode);
        InputEventParser p = lastParser;
        int stride = p == null ? 0 : p.detectedStride();
        sb.append("\nレコード長: ")
                .append(stride == 0 ? "未確定" : stride + " バイト");
        String headHex = p == null ? "" : p.firstBytesHex();
        sb.append("\n先頭32バイト: ")
                .append(headHex.isEmpty() ? "（まだ無し）" : headHex);
        return sb.toString();
    }

    /** シェルコマンドを非同期実行する。コールバックはメインスレッド。 */
    public void execAsync(final String command, final ExecCallback cb) {
        execPool.execute(() -> {
            final AdbConnection conn = connection;
            String result = null;
            if (conn != null && conn.isConnected()) {
                result = conn.execAndWait(command, 30000);
            }
            if (cb != null) {
                final String r = result;
                mainHandler.post(() -> cb.onResult(r));
            }
        });
    }

    /**
     * シェルコマンドをマーカー方式で非同期実行する（完了判定と終了コード付き）。
     * コールバックはメインスレッド。
     */
    public void execMarkedAsync(final String command, final MarkedExecCallback cb) {
        execPool.execute(() -> {
            final AdbConnection conn = connection;
            AdbConnection.ExecResult result = null;
            if (conn != null && conn.isConnected()) {
                result = conn.execMarked(command, 30000);
            }
            if (cb != null) {
                final AdbConnection.ExecResult r = result;
                mainHandler.post(() -> cb.onResult(r));
            }
        });
    }

    /** 割当先アプリを起動する。am start を試し、ダメなら monkey にフォールバック。 */
    public void launchApp(final String pkg) {
        execPool.execute(() -> {
            AdbConnection conn = connection;
            if (conn == null || !conn.isConnected()) return;
            String out = conn.execAndWait(
                    "am start -a android.intent.action.MAIN"
                            + " -c android.intent.category.LEANBACK_LAUNCHER -p " + pkg,
                    10000);
            if (out == null || out.contains("Error") || out.contains("Exception")
                    || out.contains("not found")) {
                Log.i(TAG, "am start failed for " + pkg + ", fallback to monkey: " + out);
                conn.execAndWait("monkey -p " + pkg
                        + " -c android.intent.category.LEANBACK_LAUNCHER 1", 10000);
            }
        });
    }
}
