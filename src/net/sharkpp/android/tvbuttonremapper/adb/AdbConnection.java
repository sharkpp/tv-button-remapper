package net.sharkpp.android.tvbuttonremapper.adb;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 最小 ADB クライアント。CNXN/AUTH ハンドシェイク、shell ストリームの
 * 多重化（OPEN/OKAY/WRTE/CLSE）を実装する。Android 依存なし。
 *
 * 使い方:
 *   AdbConnection conn = new AdbConnection("127.0.0.1", 5555, key, listener);
 *   conn.connect();               // ハンドシェイク完了までブロック
 *   String out = conn.execAndWait("id", 10000);
 *   AdbConnection.Stream s = conn.openStream("shell:cat ...", listener);
 */
public final class AdbConnection {

    public interface Listener {
        void onConnected(String deviceBanner);
        void onDisconnected(Exception cause);
    }

    public interface StreamListener {
        void onData(byte[] data, int off, int len);
        void onClose();
    }

    public final class Stream {
        public final int localId;
        volatile int remoteId = -1;
        /** OKAY を受けて開通したことがあるか（その後閉じても true のまま）。 */
        volatile boolean opened = false;
        volatile boolean closed = false;
        boolean closeSent = false;
        final StreamListener listener;
        final CountDownLatch openLatch = new CountDownLatch(1);

        Stream(int localId, StreamListener listener) {
            this.localId = localId;
            this.listener = listener;
        }

        public boolean isOpen() {
            return !closed && remoteId >= 0;
        }

        public void write(byte[] data) throws IOException {
            if (!isOpen()) throw new IOException("stream not open");
            send(new AdbMessage(AdbMessage.A_WRTE, localId, remoteId, data));
        }

        public void writeString(String s) throws IOException {
            write(s.getBytes(StandardCharsets.UTF_8));
        }

        public void close() {
            if (closed) return;
            closed = true;
            if (remoteId >= 0 && !closeSent) {
                closeSent = true;
                try {
                    send(new AdbMessage(AdbMessage.A_CLSE, localId, remoteId, (byte[]) null));
                } catch (Exception ignored) {
                }
            }
            streams.remove(localId);
            if (listener != null) listener.onClose();
        }
    }

    private final String host;
    private final int port;
    private final AdbKey key;
    private final Listener listener;

    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private final Object writeLock = new Object();
    private final AtomicInteger nextLocalId = new AtomicInteger(1);
    private final Map<Integer, Stream> streams = new ConcurrentHashMap<>();
    private volatile boolean connected = false;
    private final CountDownLatch disconnectLatch = new CountDownLatch(1);
    private String deviceBanner = "";
    /**
     * ハンドシェイクで署名が受け付けられず、公開鍵を送る流れになったか。
     * true の場合、TV 側に鍵が登録されていない（許可ダイアログ待ち、
     * または許可されずに終わった）ことを意味する。再接続の間隔を空ける
     * 判断に使う（ダイアログの連続表示を防ぐ）。
     */
    private volatile boolean authUsedPublicKey = false;

    public AdbConnection(String host, int port, AdbKey key, Listener listener) {
        this.host = host;
        this.port = port;
        this.key = key;
        this.listener = listener;
    }

    public boolean isConnected() {
        return connected;
    }

    public String deviceBanner() {
        return deviceBanner;
    }

    /** ハンドシェイクで公開鍵を送る流れになったか（接続失敗後でも参照できる）。 */
    public boolean authUsedPublicKey() {
        return authUsedPublicKey;
    }

    /** 接続＋ハンドシェイク。成功するとリーダースレッドを開始する。 */
    public void connect() throws Exception {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), 5000);
        s.setTcpNoDelay(true);
        socket = s;
        // ハンドシェイク中のみタイムアウト。公開鍵の許可ダイアログが
        // 出た場合に、ユーザーがリモコンで許可するまでの猶予を持たせる
        // ため 60 秒にしている（15 秒では短くて許可が間に合わない）。
        s.setSoTimeout(60000);
        try {
            handshake(s.getInputStream(), s.getOutputStream());
        } catch (Exception e) {
            closeSocket();
            throw e;
        }
        s.setSoTimeout(0);
    }

    /**
     * 任意のストリーム対でハンドシェイクする（単体テスト用の入口。
     * 通常は connect() を使う）。
     */
    public void connectStreams(InputStream input, OutputStream output) throws Exception {
        handshake(input, output);
    }

    private void handshake(InputStream input, OutputStream output) throws Exception {
        in = input;
        out = output;

        send(new AdbMessage(AdbMessage.A_CNXN, AdbMessage.A_VERSION,
                AdbMessage.MAX_PAYLOAD, "host::\0"));

        boolean authed = false;
        while (true) {
            AdbMessage msg = AdbMessage.read(in);
            switch (msg.command) {
                case AdbMessage.A_CNXN:
                    deviceBanner = stripNul(msg.dataString());
                    connected = true;
                    startReader();
                    if (listener != null) listener.onConnected(deviceBanner);
                    return;
                case AdbMessage.A_AUTH:
                    if (msg.arg0 == AdbMessage.AUTH_TOKEN) {
                        if (!authed) {
                            byte[] sig = key.signToken(msg.data);
                            send(new AdbMessage(AdbMessage.A_AUTH,
                                    AdbMessage.AUTH_SIGNATURE, 0, sig));
                            authed = true;
                        } else {
                            // 署名が受け付けられなかった → 公開鍵を送る
                            authUsedPublicKey = true;
                            String pub = key.publicKeyString();
                            send(new AdbMessage(AdbMessage.A_AUTH,
                                    AdbMessage.AUTH_RSAPUBLICKEY, 0,
                                    (pub + "\0").getBytes(StandardCharsets.UTF_8)));
                        }
                    }
                    break;
                default:
                    throw new IOException("unexpected message during handshake: "
                            + Integer.toHexString(msg.command));
            }
        }
    }

    private void startReader() {
        Thread t = new Thread(this::readerLoop, "adb-reader");
        t.setDaemon(true);
        t.start();
    }

    private void readerLoop() {
        Exception cause = null;
        try {
            while (connected) {
                AdbMessage msg = AdbMessage.read(in);
                dispatch(msg);
            }
        } catch (Exception e) {
            cause = e;
        } finally {
            boolean was = connected;
            connected = false;
            for (Stream st : streams.values()) {
                st.closed = true;
                if (st.listener != null) {
                    try { st.listener.onClose(); } catch (Exception ignored) {}
                }
                st.openLatch.countDown();
            }
            streams.clear();
            closeSocket();
            disconnectLatch.countDown();
            if (was && listener != null) listener.onDisconnected(cause);
        }
    }

    private void dispatch(AdbMessage msg) throws IOException {
        switch (msg.command) {
            case AdbMessage.A_OKAY: {
                Stream st = streams.get(msg.arg1);
                if (st != null) {
                    st.remoteId = msg.arg0;
                    st.opened = true;
                    st.openLatch.countDown();
                }
                break;
            }
            case AdbMessage.A_WRTE: {
                Stream st = streams.get(msg.arg1);
                if (st != null) {
                    // 先に OKAY を返してからデータを渡す（フロー制御）
                    send(new AdbMessage(AdbMessage.A_OKAY, st.localId, msg.arg0, (byte[]) null));
                    if (st.listener != null && msg.data != null) {
                        st.listener.onData(msg.data, 0, msg.data.length);
                    }
                }
                break;
            }
            case AdbMessage.A_CLSE: {
                Stream st = streams.get(msg.arg1);
                if (st != null) {
                    boolean needReply = !st.closeSent;
                    st.closed = true;
                    st.closeSent = true;
                    streams.remove(st.localId);
                    if (needReply) {
                        send(new AdbMessage(AdbMessage.A_CLSE, st.localId, msg.arg0, (byte[]) null));
                    }
                    if (st.listener != null) st.listener.onClose();
                    st.openLatch.countDown();
                }
                break;
            }
            default:
                // A_CNXN / A_AUTH の再送などは無視
                break;
        }
    }

    private void send(AdbMessage msg) throws IOException {
        synchronized (writeLock) {
            if (out == null) throw new IOException("not connected");
            msg.writeTo(out);
        }
    }

    /**
     * ストリームを開く。OKAY が返るまで最大 timeoutMs 待つ。
     * 失敗したら null。
     */
    public Stream openStream(String destination, StreamListener listener, long timeoutMs) {
        if (!connected) return null;
        int id = nextLocalId.getAndIncrement();
        Stream st = new Stream(id, listener);
        streams.put(id, st);
        try {
            send(new AdbMessage(AdbMessage.A_OPEN, id, 0,
                    (destination + "\0").getBytes(StandardCharsets.UTF_8)));
            boolean ok = st.openLatch.await(timeoutMs, TimeUnit.MILLISECONDS);
            // 高速なコマンドでは OKAY→WRTE→CLSE が await 復帰前に完了し
            // closed になっていることがある。開通実績（opened）で判定する。
            if (!ok || !st.opened) {
                streams.remove(id);
                return null;
            }
            return st;
        } catch (Exception e) {
            streams.remove(id);
            return null;
        }
    }

    /** execMarked の結果。 */
    public static final class ExecResult {
        /** コマンドの出力（マーカー行を除く）。 */
        public final String output;
        /** 終了コード。マーカー未受信なら -1。 */
        public final int exitCode;
        /** マーカー行を受信して完了を確認できたか。 */
        public final boolean markerSeen;
        /** タイムアウトで打ち切ったか。 */
        public final boolean timedOut;

        ExecResult(String output, int exitCode, boolean markerSeen, boolean timedOut) {
            this.output = output == null ? "" : output;
            this.exitCode = exitCode;
            this.markerSeen = markerSeen;
            this.timedOut = timedOut;
        }
    }

    /**
     * コマンドを実行し、末尾に付けたマーカー行（終了コード付き）が
     * 返ってくるまで出力を読み切ってから完了とする。
     * ストリームが途中で閉じても、マーカー未受信なら markerSeen=false で
     * 返し、成功扱いしない。
     */
    public ExecResult execMarked(String command, long timeoutMs) {
        final String token = MarkedShell.newToken();
        final MarkedShell.Accumulator acc = new MarkedShell.Accumulator(token);
        final CountDownLatch done = new CountDownLatch(1);
        Stream st = openStream("shell:" + MarkedShell.wrapCommand(command, token),
                new StreamListener() {
                    @Override
                    public void onData(byte[] data, int off, int len) {
                        acc.feed(new String(data, off, len, StandardCharsets.UTF_8));
                        if (acc.isComplete()) done.countDown();
                    }

                    @Override
                    public void onClose() {
                        acc.finish();
                        done.countDown();
                    }
                }, Math.min(timeoutMs, 10000));
        if (st == null) return new ExecResult("", -1, false, false);
        boolean finished;
        try {
            finished = done.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            st.close();
            return new ExecResult(acc.output(), -1, acc.isComplete(), true);
        }
        if (!finished) {
            st.close();
            return new ExecResult(acc.output(), -1, false, true);
        }
        if (acc.isComplete()) {
            // マーカー受信済み。ぶら下がったストリームを閉じて後片付けする。
            st.close();
        }
        return new ExecResult(acc.output(), acc.exitCode(), acc.isComplete(), false);
    }

    /** コマンドを1回実行して標準出力（＋標準エラー）を文字列で返す。失敗時は null。 */
    public String execAndWait(String command, long timeoutMs) {
        final StringBuilder sb = new StringBuilder();
        final CountDownLatch done = new CountDownLatch(1);
        Stream st = openStream("shell:" + command, new StreamListener() {
            @Override
            public void onData(byte[] data, int off, int len) {
                sb.append(new String(data, off, len, StandardCharsets.UTF_8));
            }

            @Override
            public void onClose() {
                done.countDown();
            }
        }, Math.min(timeoutMs, 10000));
        if (st == null) return null;
        try {
            if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                st.close();
                return null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        return sb.toString();
    }

    /** 切断されるまでブロックする（再接続ループ用）。 */
    public void awaitDisconnected() {
        try {
            disconnectLatch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public void close() {
        connected = false;
        closeSocket();
    }

    private void closeSocket() {
        try {
            if (socket != null) socket.close();
        } catch (Exception ignored) {
        }
        socket = null;
    }

    private static String stripNul(String s) {
        int i = s.indexOf('\0');
        return i >= 0 ? s.substring(0, i) : s;
    }
}
