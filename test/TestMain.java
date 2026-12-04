import net.sharkpp.android.tvbuttonremapper.adb.AdbConnection;
import net.sharkpp.android.tvbuttonremapper.adb.AdbKey;
import net.sharkpp.android.tvbuttonremapper.adb.AdbMessage;
import net.sharkpp.android.tvbuttonremapper.adb.GeteventParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * ADB クライアント層の JVM 単体テスト。
 * 1) メッセージヘッダ/チェックサム
 * 2) 公開鍵 blob の構造と署名
 * 3) getevent パーサ
 * 4) モック adbd とのハンドシェイク＋shell ストリーム統合テスト
 */
public class TestMain {

    static int passed = 0;

    static void check(boolean cond, String name) {
        if (!cond) throw new AssertionError("FAIL: " + name);
        passed++;
        System.out.println("ok - " + name);
    }

    public static void main(String[] args) throws Exception {
        testMessage();
        testKey();
        testParser();
        testMockServer();
        System.out.println("\nALL TESTS PASSED (" + passed + " checks)");
    }

    // ---------- 1) メッセージ ----------

    static void testMessage() throws Exception {
        // チェックサムは単純合計
        check(AdbMessage.checksum(new byte[]{1, 2, (byte) 0xff}) == 1 + 2 + 255, "checksum sum");
        check(AdbMessage.checksum(null) == 0, "checksum null");
        check(AdbMessage.checksum(new byte[0]) == 0, "checksum empty");

        AdbMessage m = new AdbMessage(AdbMessage.A_CNXN, AdbMessage.A_VERSION,
                AdbMessage.MAX_PAYLOAD, "host::\0");
        byte[] bytes = m.toBytes();
        // ヘッダがリトルエンディアンであることをバイト列で直接確認
        check(bytes.length == 24 + 7, "message length");
        check((bytes[0] & 0xff) == 0x43 && (bytes[1] & 0xff) == 0x4e
                && (bytes[2] & 0xff) == 0x58 && (bytes[3] & 0xff) == 0x4e, "CNXN LE bytes 'CNXN'");
        check(AdbMessage.getIntLE(bytes, 4) == AdbMessage.A_VERSION, "arg0 LE");
        check(AdbMessage.getIntLE(bytes, 8) == AdbMessage.MAX_PAYLOAD, "arg1 LE");
        check(AdbMessage.getIntLE(bytes, 12) == 7, "length field");
        check(AdbMessage.getIntLE(bytes, 20) == (AdbMessage.A_CNXN ^ 0xffffffff), "magic");

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        m.writeTo(bos);
        AdbMessage r = AdbMessage.read(new ByteArrayInputStream(bos.toByteArray()));
        check(r.command == AdbMessage.A_CNXN && r.arg0 == AdbMessage.A_VERSION
                && r.arg1 == AdbMessage.MAX_PAYLOAD, "roundtrip header");
        check("host::\0".equals(r.dataString()), "roundtrip payload");

        // マジック破壊で例外
        byte[] bad = bytes.clone();
        bad[20] ^= 0x01;
        boolean threw = false;
        try {
            AdbMessage.read(new ByteArrayInputStream(bad));
        } catch (Exception e) {
            threw = true;
        }
        check(threw, "bad magic rejected");
    }

    // ---------- 2) 鍵 ----------

    static void testKey() throws Exception {
        AdbKey key = AdbKey.generate("test@host");
        byte[] blob = key.publicKeyBlob();
        check(blob.length == 524, "blob length 524");
        check(AdbMessage.getIntLE(blob, 0) == 64, "blob words=64");

        BigInteger n = key.publicKey.getModulus();
        // modulus は little-endian で格納されている
        byte[] le = Arrays.copyOfRange(blob, 8, 8 + 256);
        byte[] be = new byte[256];
        for (int i = 0; i < 256; i++) be[i] = le[255 - i];
        check(new BigInteger(1, be).equals(n), "blob modulus matches");

        int exp = AdbMessage.getIntLE(blob, 8 + 512);
        check(BigInteger.valueOf(exp).equals(key.publicKey.getPublicExponent()), "blob exponent");

        // n0inv: n0 * n0inv ≡ -1 (mod 2^32)
        int n0inv = AdbMessage.getIntLE(blob, 4);
        int n0 = n.intValue();
        check(n0 * n0inv == -1, "n0inv property");

        // rr ≡ R^2 mod n (R = 2^2048)
        byte[] rrLe = Arrays.copyOfRange(blob, 8 + 256, 8 + 512);
        byte[] rrBe = new byte[256];
        for (int i = 0; i < 256; i++) rrBe[i] = rrLe[255 - i];
        BigInteger rr = new BigInteger(1, rrBe);
        check(rr.equals(BigInteger.ONE.shiftLeft(4096).mod(n)), "rr property");

        // 署名と検証
        byte[] token = new byte[20];
        new Random(42).nextBytes(token);
        byte[] sig = key.signToken(token);
        Signature v = Signature.getInstance("SHA1withRSA");
        v.initVerify(key.publicKey);
        v.update(token);
        check(v.verify(sig), "token signature verifies");

        // Base64 が java.util.Base64 でデコードでき、blob と一致する
        String pub = key.publicKeyString();
        String b64 = pub.substring(0, pub.indexOf(' '));
        byte[] decoded = java.util.Base64.getDecoder().decode(b64);
        check(Arrays.equals(decoded, blob), "base64 roundtrip");
        check(pub.endsWith(" test@host"), "public key comment");

        // 永続化形式の往復
        AdbKey restored = AdbKey.fromEncoded(key.privateEncoded(), key.publicEncoded(), "test@host");
        check(restored.publicKey.getModulus().equals(n), "encoded roundtrip modulus");
        check(Arrays.equals(restored.publicKeyBlob(), blob), "encoded roundtrip blob");
    }

    // ---------- 3) getevent パーサ ----------

    static void testParser() {
        List<String> events = new ArrayList<>();
        GeteventParser p = new GeteventParser();
        GeteventParser.Sink sink = (scan, keyName) -> events.add(scan + "/" + keyName);

        p.feedLine("/dev/input/event4: EV_MSC       MSC_SCAN             000c04e6", sink);
        check(events.isEmpty(), "no event on scan alone");
        p.feedLine("/dev/input/event4: EV_KEY       01e6                 DOWN", sink);
        check(events.size() == 1 && events.get(0).equals("000c04e6/01e6"), "DOWN pairs with scan");

        p.feedLine("/dev/input/event4: EV_MSC       MSC_SCAN             000c04e6", sink);
        p.feedLine("/dev/input/event4: EV_KEY       01e6                 UP", sink);
        check(events.size() == 1, "UP ignored");

        GeteventParser p2 = new GeteventParser();
        p2.feedLine("/dev/input/event4: EV_KEY       KEY_ASSISTANT        DOWN", sink);
        check(events.size() == 1, "DOWN without scan ignored");

        // バイト単位の分割フィードでも解析できる
        GeteventParser p3 = new GeteventParser();
        String text = "/dev/input/event4: EV_MSC       MSC_SCAN             000c0547\n"
                + "/dev/input/event4: EV_KEY       KEY_ASSISTANT        DOWN\n";
        byte[] b = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        for (int i = 0; i < b.length; i++) {
            p3.feed(b, i, 1, sink);
        }
        check(events.size() == 2 && events.get(1).equals("000c0547/KEY_ASSISTANT"),
                "byte-by-byte feed");
    }

    // ---------- 4) モック adbd 統合テスト ----------

    static void testMockServer() throws Exception {
        // このVMでは Java のループバックTCPがサンドボックスのプロキシに
        // 横取りされるため、モックとはパイプストリームで接続する。
        // プロトコル処理（ハンドシェイク/ストリーム多重化）は実ソケットと同一経路。
        AdbKey clientKey = AdbKey.generate("sharkpp@tvbuttonremapper");
        java.io.PipedOutputStream clientToServer = new java.io.PipedOutputStream();
        java.io.PipedInputStream serverIn = new java.io.PipedInputStream(clientToServer, 65536);
        java.io.PipedOutputStream serverToClient = new java.io.PipedOutputStream();
        java.io.PipedInputStream clientIn = new java.io.PipedInputStream(serverToClient, 65536);
        AtomicReference<Exception> serverError = new AtomicReference<>();
        CountDownLatch serverDone = new CountDownLatch(1);

        Thread st = new Thread(() -> {
            try {
                InputStream in = serverIn;
                OutputStream out = serverToClient;

                AdbMessage cnxn = AdbMessage.read(in);
                if (cnxn.command != AdbMessage.A_CNXN) throw new AssertionError("expected CNXN");

                // AUTH: トークンを送り、署名を拒否してもう一度送る（公開鍵要求の流れ）
                byte[] token = new byte[20];
                new Random(7).nextBytes(token);
                new AdbMessage(AdbMessage.A_AUTH, AdbMessage.AUTH_TOKEN, 0, token).writeTo(out);
                AdbMessage sigMsg = AdbMessage.read(in);
                if (sigMsg.command != AdbMessage.A_AUTH || sigMsg.arg0 != AdbMessage.AUTH_SIGNATURE) {
                    throw new AssertionError("expected AUTH SIGNATURE");
                }
                new AdbMessage(AdbMessage.A_AUTH, AdbMessage.AUTH_TOKEN, 0, token).writeTo(out);
                AdbMessage pubMsg = AdbMessage.read(in);
                if (pubMsg.command != AdbMessage.A_AUTH || pubMsg.arg0 != AdbMessage.AUTH_RSAPUBLICKEY) {
                    throw new AssertionError("expected AUTH RSAPUBLICKEY");
                }
                // 公開鍵 blob から RSAPublicKey を復元して署名を検証
                String pubStr = pubMsg.dataString().replace("\0", "").trim();
                byte[] blob = java.util.Base64.getDecoder()
                        .decode(pubStr.substring(0, pubStr.indexOf(' ')));
                byte[] le = Arrays.copyOfRange(blob, 8, 8 + 256);
                byte[] be = new byte[256];
                for (int i = 0; i < 256; i++) be[i] = le[255 - i];
                BigInteger modulus = new BigInteger(1, be);
                int exponent = AdbMessage.getIntLE(blob, 8 + 512);
                RSAPublicKey pubKey = (RSAPublicKey) KeyFactory.getInstance("RSA")
                        .generatePublic(new RSAPublicKeySpec(modulus, BigInteger.valueOf(exponent)));
                Signature v = Signature.getInstance("SHA1withRSA");
                v.initVerify(pubKey);
                v.update(token);
                if (!v.verify(sigMsg.data)) throw new AssertionError("signature verify failed");

                new AdbMessage(AdbMessage.A_CNXN, AdbMessage.A_VERSION,
                        AdbMessage.MAX_PAYLOAD, "device::ro.product.name=mock\0").writeTo(out);

                // ストリーム処理ループ
                int serverStreamId = 100;
                while (true) {
                    AdbMessage msg = AdbMessage.read(in);
                    switch (msg.command) {
                        case AdbMessage.A_OPEN: {
                            String dest = msg.dataString().replace("\0", "");
                            int remote = msg.arg0;
                            new AdbMessage(AdbMessage.A_OKAY, serverStreamId, remote, (byte[]) null)
                                    .writeTo(out);
                            if (dest.equals("shell:echo hello")) {
                                new AdbMessage(AdbMessage.A_WRTE, serverStreamId, remote, "hello\n")
                                        .writeTo(out);
                                new AdbMessage(AdbMessage.A_CLSE, serverStreamId, remote, (byte[]) null)
                                        .writeTo(out);
                            } else if (dest.startsWith("shell:getevent")) {
                                String lines = "/dev/input/event4: EV_MSC       MSC_SCAN             000c04e6\n"
                                        + "/dev/input/event4: EV_KEY       01e6                 DOWN\n";
                                new AdbMessage(AdbMessage.A_WRTE, serverStreamId, remote, lines)
                                        .writeTo(out);
                                // ストリームは開いたままにする
                            }
                            break;
                        }
                        case AdbMessage.A_OKAY:
                        case AdbMessage.A_WRTE:
                            break;
                        case AdbMessage.A_CLSE:
                            new AdbMessage(AdbMessage.A_CLSE, serverStreamId, msg.arg0, (byte[]) null)
                                    .writeTo(out);
                            break;
                        default:
                            break;
                    }
                }
            } catch (Exception e) {
                // クライアント切断時の EOF は正常終了として扱う
                if (!(e instanceof java.io.EOFException)) {
                    serverError.set(e);
                }
            } finally {
                serverDone.countDown();
            }
        }, "mock-adbd");
        st.setDaemon(true);
        st.start();

        AdbConnection conn = new AdbConnection("127.0.0.1", 0, clientKey, null);
        conn.connectStreams(clientIn, clientToServer);
        check(conn.isConnected(), "mock: connected");
        check(conn.deviceBanner().contains("ro.product.name=mock"), "mock: banner");

        String out = conn.execAndWait("echo hello", 5000);
        check("hello\n".equals(out), "mock: exec echo -> " + String.valueOf(out).trim());

        CountDownLatch scanLatch = new CountDownLatch(1);
        AtomicReference<String> gotScan = new AtomicReference<>();
        GeteventParser parser = new GeteventParser();
        AdbConnection.Stream stream = conn.openStream("shell:getevent -l /dev/input/event4",
                new AdbConnection.StreamListener() {
                    @Override
                    public void onData(byte[] data, int off, int len) {
                        parser.feed(data, off, len, (scan, keyName) -> {
                            gotScan.set(scan);
                            scanLatch.countDown();
                        });
                    }

                    @Override
                    public void onClose() {
                    }
                }, 5000);
        check(stream != null && stream.isOpen(), "mock: getevent stream open");
        check(scanLatch.await(5, TimeUnit.SECONDS), "mock: scan event received");
        check("000c04e6".equals(gotScan.get()), "mock: scan value");

        conn.close();
        try { clientToServer.close(); } catch (Exception ignored) {}
        serverDone.await(5, TimeUnit.SECONDS);
        if (serverError.get() != null) {
            throw new AssertionError("mock server error", serverError.get());
        }
        check(true, "mock: server clean finish");
    }
}
