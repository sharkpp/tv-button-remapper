package net.sharkpp.android.tvbuttonremapper;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import net.sharkpp.android.tvbuttonremapper.adb.AdbConnection;
import net.sharkpp.android.tvbuttonremapper.adb.AdbKey;
import net.sharkpp.android.tvbuttonremapper.adb.GeteventParser;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 自己 ADB 接続（127.0.0.1:5555）の管理シングルトン。
 * - 接続ループ（失敗時は指数バックオフで再接続）
 * - 接続中は getevent ストリームを常時開き、スキャンコードイベントを配信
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

    private void connectionLoop() {
        long backoffMs = 1000;
        while (running) {
            AdbConnection conn = null;
            try {
                setState(State.CONNECTING, HOST + ":" + PORT + " へ接続中…");
                AdbKey key = AdbKeyStore.load(appCtx);
                conn = new AdbConnection(HOST, PORT, key, null);
                connection = conn;
                conn.connect();
                backoffMs = 1000;
                setState(State.CONNECTED, "接続済み: " + conn.deviceBanner());
                Log.i(TAG, "connected: " + conn.deviceBanner());
                openGeteventStream(conn);
                conn.awaitDisconnected();
                Log.i(TAG, "disconnected");
            } catch (Exception e) {
                Log.w(TAG, "connect failed: " + e);
                setState(State.DISCONNECTED, "接続失敗: " + e.getMessage()
                        + "（adb tcpip 5555 と鍵許可を確認してください）");
            } finally {
                if (conn != null) conn.close();
                if (connection == conn) connection = null;
            }
            if (!running) break;
            setState(State.DISCONNECTED, "再接続待ち (" + (backoffMs / 1000) + "秒)…");
            try {
                Thread.sleep(backoffMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            backoffMs = Math.min(backoffMs * 2, 30000);
        }
        setState(State.DISCONNECTED, "停止中");
    }

    private void openGeteventStream(AdbConnection conn) {
        final GeteventParser parser = new GeteventParser();
        AdbConnection.Stream st = conn.openStream(
                "shell:getevent -l " + INPUT_DEVICE,
                new AdbConnection.StreamListener() {
                    @Override
                    public void onData(byte[] data, int off, int len) {
                        parser.feed(data, off, len, (scan, keyName) -> {
                            for (ScanListener l : scanListeners) {
                                try {
                                    l.onScan(scan, keyName);
                                } catch (Exception e) {
                                    Log.w(TAG, "scan listener error", e);
                                }
                            }
                        });
                    }

                    @Override
                    public void onClose() {
                        Log.i(TAG, "getevent stream closed");
                    }
                }, 10000);
        if (st == null) {
            Log.w(TAG, "failed to open getevent stream");
        }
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
