import net.sharkpp.android.tvbuttonremapper.GlobalKeys;
import net.sharkpp.android.tvbuttonremapper.adb.AdbConnection;
import net.sharkpp.android.tvbuttonremapper.adb.AdbKey;
import net.sharkpp.android.tvbuttonremapper.adb.AdbMessage;
import net.sharkpp.android.tvbuttonremapper.adb.InputEventParser;
import net.sharkpp.android.tvbuttonremapper.adb.MarkedShell;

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
 * 3) input_event バイナリパーサ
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
        testInputEventParser();
        testMarkedShell();
        testGlobalKeys();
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

    // ---------- 3) input_event バイナリパーサ ----------

    /** input_event レコード（arm64: 24バイト、リトルエンディアン）を組み立てる。 */
    static byte[] evRecord(int type, int code, int value) {
        byte[] r = new byte[InputEventParser.RECORD_SIZE];
        // sec(8) + usec(8) は 0 でよい（パーサは見ない）
        r[16] = (byte) type;
        r[17] = (byte) (type >> 8);
        r[18] = (byte) code;
        r[19] = (byte) (code >> 8);
        r[20] = (byte) value;
        r[21] = (byte) (value >> 8);
        r[22] = (byte) (value >> 16);
        r[23] = (byte) (value >> 24);
        return r;
    }

    static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int pos = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }

    /** 実機で確認済みの Netflix ボタン押下フレーム（scan 0x000c0547 + KEY_ASSISTANT(583) DOWN + SYN）。 */
    static byte[] netflixFrame() {
        return concat(
                evRecord(InputEventParser.EV_MSC, InputEventParser.MSC_SCAN, 0x000c0547),
                evRecord(InputEventParser.EV_KEY, 583, 1),
                evRecord(0, 0, 0)); // EV_SYN
    }

    /** 実機で確認済みの Hulu ボタン押下フレーム（scan 0x000c04e6 + code 0x01e6 DOWN + SYN）。 */
    static byte[] huluFrame() {
        return concat(
                evRecord(InputEventParser.EV_MSC, InputEventParser.MSC_SCAN, 0x000c04e6),
                evRecord(InputEventParser.EV_KEY, 0x01e6, 1),
                evRecord(0, 0, 0)); // EV_SYN
    }

    static void testInputEventParser() {
        List<String> events = new ArrayList<>();
        InputEventParser.Sink sink = (scan, keyCode) -> events.add(scan + "/" + keyCode);

        // Netflix: スキャン単独では発火せず、DOWN と対で発火する
        InputEventParser p = new InputEventParser();
        byte[] scanOnly = evRecord(InputEventParser.EV_MSC, InputEventParser.MSC_SCAN, 0x000c0547);
        p.feed(scanOnly, 0, scanOnly.length, sink);
        check(events.isEmpty(), "binev: no event on scan alone");
        byte[] down = evRecord(InputEventParser.EV_KEY, 583, 1);
        p.feed(down, 0, down.length, sink);
        check(events.size() == 1 && events.get(0).equals("000c0547/0247"),
                "binev: Netflix DOWN pairs with scan -> " + events);

        // UP（value=0）と長押しリピート（value=2）は無視される
        InputEventParser p2 = new InputEventParser();
        byte[] upFrame = concat(
                evRecord(InputEventParser.EV_MSC, InputEventParser.MSC_SCAN, 0x000c04e6),
                evRecord(InputEventParser.EV_KEY, 0x01e6, 0),
                evRecord(InputEventParser.EV_MSC, InputEventParser.MSC_SCAN, 0x000c04e6),
                evRecord(InputEventParser.EV_KEY, 0x01e6, 2));
        p2.feed(upFrame, 0, upFrame.length, sink);
        check(events.size() == 1, "binev: UP and autorepeat ignored");

        // スキャンの無い DOWN は無視される
        InputEventParser p3 = new InputEventParser();
        p3.feed(down, 0, down.length, sink);
        check(events.size() == 1, "binev: DOWN without scan ignored");

        // MSC_SCAN 以外の EV_MSC は pending scan にならない
        InputEventParser p4 = new InputEventParser();
        byte[] otherMsc = concat(evRecord(InputEventParser.EV_MSC, 0x00, 0x000c0547), down);
        p4.feed(otherMsc, 0, otherMsc.length, sink);
        check(events.size() == 1, "binev: non-MSC_SCAN ignored");

        // Hulu フレーム一括フィード
        InputEventParser p5 = new InputEventParser();
        byte[] hulu = huluFrame();
        p5.feed(hulu, 0, hulu.length, sink);
        check(events.size() == 2 && events.get(1).equals("000c04e6/01e6"),
                "binev: Hulu frame -> " + events);

        // チャンク境界がレコード境界と一致しない（7バイトずつ）でも解析できる
        InputEventParser p6 = new InputEventParser();
        byte[] two = concat(netflixFrame(), huluFrame());
        for (int i = 0; i < two.length; i += 7) {
            p6.feed(two, i, Math.min(7, two.length - i), sink);
        }
        check(events.size() == 4
                && events.get(2).equals("000c0547/0247")
                && events.get(3).equals("000c04e6/01e6"),
                "binev: 7-byte chunked feed -> " + events);

        // 1バイトずつでも解析できる
        InputEventParser p7 = new InputEventParser();
        byte[] nf = netflixFrame();
        for (int i = 0; i < nf.length; i++) {
            p7.feed(nf, i, 1, sink);
        }
        check(events.size() == 5 && events.get(4).equals("000c0547/0247"),
                "binev: byte-by-byte feed");

        // オフセット付きフィード（大きなバッファの一部）でも正しく読む
        InputEventParser p8 = new InputEventParser();
        byte[] padded = concat(new byte[]{9, 9, 9}, huluFrame(), new byte[]{7});
        p8.feed(padded, 3, huluFrame().length, sink);
        check(events.size() == 6 && events.get(5).equals("000c04e6/01e6"),
                "binev: offset feed");
    }

    // ---------- 3.5) マーカー方式シェル ----------

    static void testMarkedShell() {
        String token = "__TVBR_RC_abc123__";
        check(MarkedShell.wrapCommand("pm disable-user --user 0 a.b", token)
                .equals("pm disable-user --user 0 a.b; echo __TVBR_RC_abc123__$?"),
                "marker: wrap command");
        String gen = MarkedShell.newToken();
        check(gen.startsWith("__TVBR_RC_") && gen.endsWith("__"), "marker: token format");

        // チャンク分割されても検出できる
        MarkedShell.Accumulator acc = new MarkedShell.Accumulator(token);
        acc.feed("Component {a/b} new state: dis");
        check(!acc.isComplete(), "marker: not complete before marker");
        acc.feed("abled\n__TVBR");
        check(!acc.isComplete(), "marker: split token not complete");
        acc.feed("_RC_abc123__0\n");
        check(acc.isComplete(), "marker: complete");
        check(acc.exitCode() == 0, "marker: rc 0");
        check(acc.output().equals("Component {a/b} new state: disabled"),
                "marker: output excludes marker line");

        // CRLF でもよい
        MarkedShell.Accumulator acc2 = new MarkedShell.Accumulator(token);
        acc2.feed("some error\r\n__TVBR_RC_abc123__1\r\n");
        check(acc2.isComplete() && acc2.exitCode() == 1, "marker: crlf rc1");
        check(acc2.output().equals("some error"), "marker: crlf output");

        // 改行なしで終わるマーカーは finish() で確定する
        MarkedShell.Accumulator acc3 = new MarkedShell.Accumulator(token);
        acc3.feed("out\n__TVBR_RC_abc123__0");
        check(!acc3.isComplete(), "marker: unterminated not complete yet");
        acc3.finish();
        check(acc3.isComplete() && acc3.exitCode() == 0 && acc3.output().equals("out"),
                "marker: finish completes");

        // 終了コードの数字が途中の段階では確定しない（1 の後に 2 が来て 12 になる等）
        MarkedShell.Accumulator acc4 = new MarkedShell.Accumulator(token);
        acc4.feed("__TVBR_RC_abc123__1");
        check(!acc4.isComplete(), "marker: partial digits not complete");
        acc4.feed("2\n");
        check(acc4.isComplete() && acc4.exitCode() == 12, "marker: rc 12");
    }

    // ---------- 3.6) グローバルキー解析と状態検証 ----------

    static void testGlobalKeys() {
        String comp = "com.sony.dtv.sonyvendorservice/"
                + "com.sony.dtv.sonyvendorservice.remotekey.GlobalKeyReceiver";
        String dump = "  KEYCODE_BUTTON_4=" + comp + ",dispatchWhenNonInteractive=false\n"
                + "  KEYCODE_BUTTON_8=com.sony.dtv.sonyvendorservice/.remotekey.GlobalKeyReceiver"
                + ",dispatchWhenNonInteractive=false\n"
                + "  KEYCODE_TV=com.sony.dtv.tvx/com.sony.dtv.tvx.tvplayer.main.GlobalKeyReceiver"
                + ",dispatchWhenNonInteractive=false\n"
                + "  mShowingDream=false\n";
        List<String[]> keys = GlobalKeys.parse(dump);
        check(keys.size() == 3, "globalkeys: count=" + keys.size());
        check(keys.get(0)[1].equals(comp), "globalkeys: full class kept");
        check(keys.get(1)[1].equals(comp), "globalkeys: relative class expanded");
        check(GlobalKeys.normalizeComponent("a.b/a.b.C").equals("a.b/a.b.C"),
                "normalize: full kept");
        check(GlobalKeys.normalizeComponent("a.b/.C").equals("a.b/a.b.C"),
                "normalize: dot expanded");
        check(GlobalKeys.normalizeComponent("a.b/C").equals("a.b/a.b.C"),
                "normalize: simple name expanded");
        check(GlobalKeys.packageOf(comp).equals("com.sony.dtv.sonyvendorservice"),
                "globalkeys: packageOf");
        check(GlobalKeys.classOf(comp).equals(
                "com.sony.dtv.sonyvendorservice.remotekey.GlobalKeyReceiver"),
                "globalkeys: classOf");

        // コマンド組み立て: 切替はコンポーネント単位ではなくパッケージ単位。
        // シェル UID はコンポーネント状態を一切変更できない（Android 7 以降の
        // PackageManagerService の制限、v2.1/v2.2 で実機確認済み）ため、
        // パッケージ全体に対して disable-user / enable を実行する。
        String pkg = "com.sony.dtv.sonyvendorservice";
        check(GlobalKeys.toggleCommand(pkg, true)
                        .equals("pm disable-user --user 0 " + pkg),
                "toggle: disable is package-level disable-user");
        check(GlobalKeys.toggleCommand(pkg, false)
                        .equals("pm enable --user 0 " + pkg),
                "toggle: enable is package-level enable");

        // パッケージ状態の検証: dumpsys package の `User 0: ... enabled=<n>` を読む。
        // disable-user で無効化した状態（enabled=3 / DISABLED_USER）。
        String dumpDisabledUserPkg = "Packages:\n"
                + "  Package [com.sony.dtv.sonyvendorservice] (abc):\n"
                + "    userId=10143\n"
                + "    User 0: ceDataInode=1 installed=true hidden=false suspended=false"
                + " distractionFlags=0 stopped=false notLaunched=false enabled=3"
                + " instant=false virtual=false\n"
                + "      gids=[3003]\n";
        GlobalKeys.PackageStateResult psr = GlobalKeys.verifyPackageState(dumpDisabledUserPkg);
        check(psr.status == GlobalKeys.PackageState.DISABLED_USER,
                "pkgstate: enabled=3 is DISABLED_USER");
        check(psr.enabledValue == 3, "pkgstate: enabled value 3");
        check(psr.excerpt.contains("enabled=3"), "pkgstate: excerpt has User 0 line");

        // 既定状態（enabled=0 / DEFAULT）と有効状態（enabled=1 / ENABLED）。
        String dumpDefaultPkg = "Packages:\n"
                + "  Package [com.sony.dtv.sonyvendorservice] (abc):\n"
                + "    User 0: ceDataInode=1 installed=true hidden=false enabled=0\n";
        check(GlobalKeys.verifyPackageState(dumpDefaultPkg).status
                == GlobalKeys.PackageState.ENABLED_OR_DEFAULT,
                "pkgstate: enabled=0 is ENABLED_OR_DEFAULT");
        check(GlobalKeys.verifyPackageState(dumpDefaultPkg).enabledValue == 0,
                "pkgstate: enabled value 0");
        String dumpEnabledPkg = dumpDefaultPkg.replace("enabled=0", "enabled=1");
        check(GlobalKeys.verifyPackageState(dumpEnabledPkg).status
                == GlobalKeys.PackageState.ENABLED_OR_DEFAULT,
                "pkgstate: enabled=1 is ENABLED_OR_DEFAULT");

        // 他ユーザーの行が先にあっても User 0 の行を読む（User 10: にも誤爆しない）。
        String dumpMultiUser = "Packages:\n"
                + "  Package [com.sony.dtv.sonyvendorservice] (abc):\n"
                + "    User 1: ceDataInode=0 installed=false hidden=false enabled=3\n"
                + "    User 10: ceDataInode=0 installed=false hidden=false enabled=3\n"
                + "    User 0: ceDataInode=1 installed=true hidden=false enabled=0\n";
        GlobalKeys.PackageStateResult multi = GlobalKeys.verifyPackageState(dumpMultiUser);
        check(multi.status == GlobalKeys.PackageState.ENABLED_OR_DEFAULT
                && multi.enabledValue == 0, "pkgstate: reads User 0, not other users");

        // 想定外の値（enabled=2）は UNKNOWN だが値と抜粋は残る。
        String dumpWeird = dumpDefaultPkg.replace("enabled=0", "enabled=2");
        GlobalKeys.PackageStateResult weird = GlobalKeys.verifyPackageState(dumpWeird);
        check(weird.status == GlobalKeys.PackageState.UNKNOWN
                && weird.enabledValue == 2, "pkgstate: enabled=2 is UNKNOWN with value");

        check(GlobalKeys.verifyPackageState("まったく関係ない出力").status
                == GlobalKeys.PackageState.UNKNOWN, "pkgstate: unknown on garbage");
        check(GlobalKeys.verifyPackageState(null).status
                == GlobalKeys.PackageState.UNKNOWN, "pkgstate: unknown on null");
        check(GlobalKeys.verifyPackageState("").status
                == GlobalKeys.PackageState.UNKNOWN, "pkgstate: unknown on empty");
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
                            } else if (dest.contains("echo __TVBR_RC_")) {
                                // マーカー方式 exec の模擬。末尾 "; echo <token>$?" から
                                // トークンを取り出し、コマンドに応じた出力＋マーカー行を返す。
                                String tokenPart = dest.substring(
                                        dest.lastIndexOf("echo ") + 5, dest.length() - 2);
                                String body;
                                int rc;
                                boolean withMarker = true;
                                if (dest.contains("pm disable-user")) {
                                    body = "Package {com.sony.dtv.sonyvendorservice}"
                                            + " new state: disabled-user\n";
                                    rc = 0;
                                } else if (dest.contains("failcmd")) {
                                    body = "java.lang.SecurityException: cannot change state\n";
                                    rc = 1;
                                } else if (dest.contains("nomarker")) {
                                    body = "partial output without marker\n";
                                    rc = 0;
                                    withMarker = false;
                                } else {
                                    body = "ok\n";
                                    rc = 0;
                                }
                                new AdbMessage(AdbMessage.A_WRTE, serverStreamId, remote, body)
                                        .writeTo(out);
                                if (withMarker) {
                                    new AdbMessage(AdbMessage.A_WRTE, serverStreamId, remote,
                                            tokenPart + rc + "\n").writeTo(out);
                                }
                                new AdbMessage(AdbMessage.A_CLSE, serverStreamId, remote, (byte[]) null)
                                        .writeTo(out);
                            } else if (dest.equals("shell:cat /dev/input/event4")) {
                                // 入力デバイスのバイナリストリームの模擬:
                                // Hulu フレーム（バイナリ）を送り、ストリームは開いたままにする
                                new AdbMessage(AdbMessage.A_WRTE, serverStreamId, remote, huluFrame())
                                        .writeTo(out);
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

        // マーカー方式 exec: 正常系（終了コード 0、マーカー行は出力に含めない）
        AdbConnection.ExecResult r1 = conn.execMarked(
                GlobalKeys.toggleCommand("com.sony.dtv.sonyvendorservice", true), 5000);
        check(r1.markerSeen && r1.exitCode == 0, "mock: execMarked marker+rc0");
        check(r1.output.contains("new state: disabled-user") && !r1.output.contains("__TVBR_RC_"),
                "mock: execMarked output excludes marker");

        // マーカー方式 exec: 失敗系（終了コード 1 が取れる）
        AdbConnection.ExecResult r2 = conn.execMarked("failcmd", 5000);
        check(r2.markerSeen && r2.exitCode == 1, "mock: execMarked rc1");
        check(r2.output.contains("SecurityException"), "mock: execMarked error output");

        // マーカー方式 exec: マーカーなしで閉じたら成功扱いしない
        AdbConnection.ExecResult r3 = conn.execMarked("nomarker", 5000);
        check(!r3.markerSeen && r3.output.contains("partial output"),
                "mock: execMarked no-marker not success");

        CountDownLatch scanLatch = new CountDownLatch(1);
        AtomicReference<String> gotScan = new AtomicReference<>();
        InputEventParser parser = new InputEventParser();
        AdbConnection.Stream stream = conn.openStream("shell:cat /dev/input/event4",
                new AdbConnection.StreamListener() {
                    @Override
                    public void onData(byte[] data, int off, int len) {
                        parser.feed(data, off, len, (scan, keyCode) -> {
                            gotScan.set(scan);
                            scanLatch.countDown();
                        });
                    }

                    @Override
                    public void onClose() {
                    }
                }, 5000);
        check(stream != null && stream.isOpen(), "mock: input stream open");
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
