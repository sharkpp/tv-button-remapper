package net.sharkpp.android.tvbuttonremapper;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import net.sharkpp.android.tvbuttonremapper.adb.AdbConnection;
import net.sharkpp.android.tvbuttonremapper.adb.AdbKey;
import net.sharkpp.android.tvbuttonremapper.adb.InputEventParser;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 自己 ADB 接続（127.0.0.1:5555）の管理シングルトン。
 * - 接続ループ（失敗時は指数バックオフで再接続）
 * - 接続中は `cat /dev/input/event4` のバイナリストリームを常時開き、
 *   input_event レコードをパースしてスキャンコードイベントを配信する。
 *   ストリームが終了したら接続ごと閉じ、再接続フローで張り直す
 * - シェルコマンドの非同期実行（execAsync）
 * コールバックは原則メインスレッドで呼ぶ（ScanListener は配信スレッドから
 * 直接呼ぶ場合があるので、UI 側は Handler で受けること）。
 */
public final class AdbManager {

    private static final String TAG = "ButtonRemap/ADB";
    public static final String HOST = "127.0.0.1";
    public static final int PORT = 5555;
    public static final String INPUT_DEVICE = "/dev/input/event4";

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

    // ---- 入力ストリームの診断情報（実機切り分け用に UI から参照する） ----
    /** "未開始" / "稼働中" / "終了: ..." / "開始失敗" など。 */
    private volatile String inputStatus = "未開始";
    /** 現在の入力ストリームで受信したバイト数（ストリームを開くたびに 0 から）。 */
    private volatile long inputBytes = 0;
    /** パースできたキー押下イベントの累計（接続をまたいで累計）。 */
    private volatile long inputEventCount = 0;
    /** 最後に受信したスキャンコード（無ければ null）。 */
    private volatile String lastScanCode = null;
    /** 現在の入力ストリームのパーサ（レコード長・先頭バイトの診断用）。 */
    private volatile InputEventParser inputParser;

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

    /** 許可待ち（公開鍵認証が必要だった）場合の再試行間隔の初期値と上限。 */
    private static final long AUTH_RETRY_INITIAL_MS = 2 * 60_000;
    private static final long AUTH_RETRY_MAX_MS = 10 * 60_000;
    /** 接続拒否（ポートが閉じている）がこの時間続いたら TCP モード解除の案内を出す。 */
    private static final long REFUSED_GUIDANCE_AFTER_MS = 60_000;

    private long authBackoffMs = AUTH_RETRY_INITIAL_MS;
    private long refusedSinceMs = 0;

    private void connectionLoop() {
        long backoffMs = 1000;
        while (running) {
            AdbConnection conn = null;
            long sleepMs = backoffMs;
            boolean keepDetail = false;
            try {
                setState(State.CONNECTING, HOST + ":" + PORT + " へ接続中…");
                AdbKey key = AdbKeyStore.load(appCtx);
                conn = new AdbConnection(HOST, PORT, key, null);
                connection = conn;
                conn.connect();
                backoffMs = 1000;
                authBackoffMs = AUTH_RETRY_INITIAL_MS;
                refusedSinceMs = 0;
                recordConnected();
                setState(State.CONNECTED, "接続済み: " + conn.deviceBanner());
                Log.i(TAG, "connected: " + conn.deviceBanner());
                openInputStream(conn);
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
                    sleepMs = authBackoffMs;
                    authBackoffMs = Math.min(authBackoffMs * 2, AUTH_RETRY_MAX_MS);
                    backoffMs = 1000;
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
                if (conn != null) conn.close();
                if (connection == conn) connection = null;
            }
            if (!running) break;
            if (!keepDetail) {
                setState(State.DISCONNECTED, "再接続待ち (" + (sleepMs / 1000) + "秒)…");
            }
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            // 上限は短めにする: 入力デバイス（リモコン）がスリープから
            // 戻った直後の再接続が遅れると、その間のキー押下を取りこぼす
            backoffMs = Math.min(backoffMs * 2, 5000);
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
        EventLog.record(appCtx, "CONNECTED");
    }

    private void recordDisconnected() {
        android.content.SharedPreferences p = statsPrefs();
        p.edit().putLong("disconnects", p.getLong("disconnects", 0) + 1)
                .putLong("last_disconnected_at", System.currentTimeMillis())
                .apply();
        EventLog.record(appCtx, "DISCONNECTED");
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

    /**
     * 入力デバイスのバイナリストリームを開く。
     * v2.3 までは `getevent -l` のテキスト出力を使っていたが、PTY のない
     * shell: ストリームでは getevent の標準出力がブロックバッファリング
     * され実機でイベントが届かなかったため、`cat` で生レコードを読む方式に
     * 変更した（詳細は InputEventParser のコメント参照）。
     * ストリームが終了したら、接続ごと閉じて再接続フローに乗せ、
     * 再接続時にストリームも張り直す。
     */
    private void openInputStream(final AdbConnection conn) {
        final InputEventParser parser = new InputEventParser();
        inputParser = parser;
        inputBytes = 0;
        inputStatus = "開始中";
        AdbConnection.Stream st = conn.openStream(
                "shell:cat " + INPUT_DEVICE,
                new AdbConnection.StreamListener() {
                    @Override
                    public void onData(byte[] data, int off, int len) {
                        inputBytes += len;
                        parser.feed(data, off, len, (scan, keyCode) -> {
                            lastScanCode = scan;
                            inputEventCount++;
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
                        inputStatus = "終了（受信 " + inputBytes + " バイト）→ 再接続します";
                        Log.i(TAG, "input stream closed after " + inputBytes
                                + " bytes; closing connection to reopen via reconnect loop");
                        // 再接続フローに乗せてストリームを張り直す。
                        // 接続自体が切断処理中の場合は close() は冪等で無害。
                        if (connection == conn) {
                            conn.close();
                        }
                    }
                }, 10000);
        if (st == null) {
            inputStatus = "開始失敗（ストリームを開けませんでした）→ 再接続します";
            Log.w(TAG, "failed to open input stream; closing connection to retry");
            if (connection == conn) {
                conn.close();
            }
        } else {
            inputStatus = "稼働中";
        }
    }

    // ---- 診断情報（UI 表示用） ----

    public String inputStatus() {
        return inputStatus;
    }

    public long inputBytes() {
        return inputBytes;
    }

    public long inputEventCount() {
        return inputEventCount;
    }

    public String lastScanCode() {
        return lastScanCode;
    }

    /** メイン画面・学習画面にそのまま出せる診断テキスト。 */
    public String inputDiagnosticsText() {
        StringBuilder sb = new StringBuilder();
        sb.append("入力ストリーム: ").append(inputStatus);
        sb.append(" / 受信 ").append(inputBytes).append(" バイト");
        sb.append(" / 検出 ").append(inputEventCount).append(" 件");
        sb.append("\n最終スキャン: ")
                .append(lastScanCode == null ? "（まだ無し）" : lastScanCode);
        InputEventParser p = inputParser;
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
