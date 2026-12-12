import net.sharkpp.android.tvbuttonremapper.ForegroundApp;
import net.sharkpp.android.tvbuttonremapper.GlobalKeys;
import net.sharkpp.android.tvbuttonremapper.InputDevices;
import net.sharkpp.android.tvbuttonremapper.KeyNames;
import net.sharkpp.android.tvbuttonremapper.ReconnectPolicy;
import net.sharkpp.android.tvbuttonremapper.ServiceButtons;
import net.sharkpp.android.tvbuttonremapper.ToastHunt;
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
        testKeyNames();
        testToastHunt();
        testServiceButtons();
        testInputDevices();
        testForegroundApp();
        testReconnectPolicy();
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

        // 署名と検証（adbd と同じ方式: トークンを SHA-1 ダイジェスト
        // そのものとして DigestInfo を組み立て NONEwithRSA で検証する。
        // SHA1withRSA で検証できてしまうと adbd 互換にならない）
        byte[] token = new byte[20];
        new Random(42).nextBytes(token);
        byte[] sig = key.signToken(token);
        Signature v = Signature.getInstance("NONEwithRSA");
        v.initVerify(key.publicKey);
        v.update(AdbKey.digestInfo(token));
        check(v.verify(sig), "token signature verifies (adbd style)");
        Signature wrong = Signature.getInstance("SHA1withRSA");
        wrong.initVerify(key.publicKey);
        wrong.update(token);
        boolean wrongOk;
        try {
            wrongOk = wrong.verify(sig);
        } catch (Exception e) {
            wrongOk = false;
        }
        check(!wrongOk, "token signature is NOT plain SHA1withRSA");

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

    // フィクスチャのタイムスタンプは現実的な値にする。全部 0 だと誤った
    // ストライドでも type 位置が 0（EV_SYN）に見えてしまい、自動判別の
    // テストにならないため。
    static final int FIX_SEC = 1700000123;
    static final int FIX_USEC = 456789;

    static void putLe(byte[] r, int off, int value, int bytes) {
        for (int i = 0; i < bytes; i++) r[off + i] = (byte) (value >> (8 * i));
    }

    /** input_event レコード（64ビット: 24バイト、リトルエンディアン）を組み立てる。 */
    static byte[] evRecord(int type, int code, int value) {
        byte[] r = new byte[InputEventParser.STRIDE_24];
        // timeval は 8 バイトずつだが、値は int の範囲なので下位4バイトのみ
        // （putLe に 8 を渡すと int シフトが 32 で折り返して壊れるため分ける）
        putLe(r, 0, FIX_SEC, 4);
        putLe(r, 4, 0, 4);
        putLe(r, 8, FIX_USEC, 4);
        putLe(r, 12, 0, 4);
        putLe(r, 16, type, 2);
        putLe(r, 18, code, 2);
        putLe(r, 20, value, 4);
        return r;
    }

    /** input_event レコード（32ビット compat: 16バイト、リトルエンディアン）を組み立てる。 */
    static byte[] evRecord16(int type, int code, int value) {
        byte[] r = new byte[InputEventParser.STRIDE_16];
        putLe(r, 0, FIX_SEC, 4);
        putLe(r, 4, FIX_USEC, 4);
        putLe(r, 8, type, 2);
        putLe(r, 10, code, 2);
        putLe(r, 12, value, 4);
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

    /** 16バイト形式の Netflix フレーム。 */
    static byte[] netflixFrame16() {
        return concat(
                evRecord16(InputEventParser.EV_MSC, InputEventParser.MSC_SCAN, 0x000c0547),
                evRecord16(InputEventParser.EV_KEY, 583, 1),
                evRecord16(0, 0, 0)); // EV_SYN
    }

    /** 16バイト形式の Hulu フレーム。 */
    static byte[] huluFrame16() {
        return concat(
                evRecord16(InputEventParser.EV_MSC, InputEventParser.MSC_SCAN, 0x000c04e6),
                evRecord16(InputEventParser.EV_KEY, 0x01e6, 1),
                evRecord16(0, 0, 0)); // EV_SYN
    }

    static void testInputEventParser() {
        // ---- 24バイト形式（64ビット） ----

        // Netflix: スキャン単独では発火せず、DOWN と対で発火する。
        // レコード長は判別が済むまで未確定（0）。
        {
            List<String> events = new ArrayList<>();
            InputEventParser.Sink sink = (scan, keyCode) -> events.add(scan + "/" + keyCode);
            InputEventParser p = new InputEventParser();
            byte[] scanOnly = evRecord(InputEventParser.EV_MSC,
                    InputEventParser.MSC_SCAN, 0x000c0547);
            p.feed(scanOnly, 0, scanOnly.length, sink);
            check(events.isEmpty(), "binev24: no event on scan alone");
            check(p.detectedStride() == 0, "binev24: stride undetermined on 1 record");
            byte[] rest = concat(evRecord(InputEventParser.EV_KEY, 583, 1), evRecord(0, 0, 0));
            p.feed(rest, 0, rest.length, sink);
            check(events.size() == 1 && events.get(0).equals("000c0547/0247"),
                    "binev24: Netflix DOWN pairs with scan -> " + events);
            check(p.detectedStride() == InputEventParser.STRIDE_24,
                    "binev24: locked to 24");
        }

        // UP（value=0）と長押しリピート（value=2）は無視される
        {
            List<String> events = new ArrayList<>();
            InputEventParser.Sink sink = (scan, keyCode) -> events.add(scan + "/" + keyCode);
            InputEventParser p = new InputEventParser();
            byte[] upFrame = concat(
                    evRecord(InputEventParser.EV_MSC, InputEventParser.MSC_SCAN, 0x000c04e6),
                    evRecord(InputEventParser.EV_KEY, 0x01e6, 0),
                    evRecord(InputEventParser.EV_MSC, InputEventParser.MSC_SCAN, 0x000c04e6),
                    evRecord(InputEventParser.EV_KEY, 0x01e6, 2));
            p.feed(upFrame, 0, upFrame.length, sink);
            check(events.isEmpty(), "binev24: UP and autorepeat ignored");
        }

        // スキャンの無い DOWN は無視される（ロック後に単独 DOWN を流す）
        {
            List<String> events = new ArrayList<>();
            InputEventParser.Sink sink = (scan, keyCode) -> events.add(scan + "/" + keyCode);
            InputEventParser p = new InputEventParser();
            byte[] hulu = huluFrame();
            p.feed(hulu, 0, hulu.length, sink);
            check(events.size() == 1, "binev24: hulu frame fires once");
            byte[] bareDown = concat(evRecord(InputEventParser.EV_KEY, 583, 1), evRecord(0, 0, 0));
            p.feed(bareDown, 0, bareDown.length, sink);
            check(events.size() == 1, "binev24: DOWN without scan ignored");
        }

        // MSC_SCAN 以外の EV_MSC は pending scan にならない
        {
            List<String> events = new ArrayList<>();
            InputEventParser.Sink sink = (scan, keyCode) -> events.add(scan + "/" + keyCode);
            InputEventParser p = new InputEventParser();
            byte[] otherMsc = concat(
                    evRecord(InputEventParser.EV_MSC, 0x00, 0x000c0547),
                    evRecord(InputEventParser.EV_KEY, 583, 1),
                    evRecord(0, 0, 0));
            p.feed(otherMsc, 0, otherMsc.length, sink);
            check(events.isEmpty(), "binev24: non-MSC_SCAN ignored");
        }

        // Hulu フレーム一括フィード
        {
            List<String> events = new ArrayList<>();
            InputEventParser.Sink sink = (scan, keyCode) -> events.add(scan + "/" + keyCode);
            InputEventParser p = new InputEventParser();
            byte[] hulu = huluFrame();
            p.feed(hulu, 0, hulu.length, sink);
            check(events.size() == 1 && events.get(0).equals("000c04e6/01e6"),
                    "binev24: Hulu frame -> " + events);
        }

        // チャンク境界がレコード境界と一致しない（7バイトずつ）でも解析できる
        {
            List<String> events = new ArrayList<>();
            InputEventParser.Sink sink = (scan, keyCode) -> events.add(scan + "/" + keyCode);
            InputEventParser p = new InputEventParser();
            byte[] two = concat(netflixFrame(), huluFrame());
            for (int i = 0; i < two.length; i += 7) {
                p.feed(two, i, Math.min(7, two.length - i), sink);
            }
            check(events.size() == 2
                    && events.get(0).equals("000c0547/0247")
                    && events.get(1).equals("000c04e6/01e6"),
                    "binev24: 7-byte chunked feed -> " + events);
            check(p.detectedStride() == InputEventParser.STRIDE_24,
                    "binev24: chunked feed locked to 24");
        }

        // 1バイトずつでも解析できる
        {
            List<String> events = new ArrayList<>();
            InputEventParser.Sink sink = (scan, keyCode) -> events.add(scan + "/" + keyCode);
            InputEventParser p = new InputEventParser();
            byte[] nf = netflixFrame();
            for (int i = 0; i < nf.length; i++) {
                p.feed(nf, i, 1, sink);
            }
            check(events.size() == 1 && events.get(0).equals("000c0547/0247"),
                    "binev24: byte-by-byte feed");
        }

        // オフセット付きフィード（大きなバッファの一部）でも正しく読む
        {
            List<String> events = new ArrayList<>();
            InputEventParser.Sink sink = (scan, keyCode) -> events.add(scan + "/" + keyCode);
            InputEventParser p = new InputEventParser();
            byte[] padded = concat(new byte[]{9, 9, 9}, huluFrame(), new byte[]{7});
            p.feed(padded, 3, huluFrame().length, sink);
            check(events.size() == 1 && events.get(0).equals("000c04e6/01e6"),
                    "binev24: offset feed");
        }

        // 先頭バイトダンプ（24バイト形式の Netflix 先頭レコード）
        {
            InputEventParser p = new InputEventParser();
            InputEventParser.Sink sink = (scan, keyCode) -> { };
            byte[] nf = netflixFrame();
            p.feed(nf, 0, nf.length, sink);
            check(p.firstBytesHex().startsWith(
                    "7b f1 53 65 00 00 00 00 55 f8 06 00 00 00 00 00"
                            + " 04 00 04 00 47 05 0c 00"),
                    "binev24: first bytes hex -> " + p.firstBytesHex());
        }

        // ---- 16バイト形式（32ビット compat） ----

        // Netflix フレームで 16 にロックして検出できる
        {
            List<String> events = new ArrayList<>();
            InputEventParser.Sink sink = (scan, keyCode) -> events.add(scan + "/" + keyCode);
            InputEventParser p = new InputEventParser();
            byte[] nf = netflixFrame16();
            p.feed(nf, 0, nf.length, sink);
            check(events.size() == 1 && events.get(0).equals("000c0547/0247"),
                    "binev16: Netflix frame -> " + events);
            check(p.detectedStride() == InputEventParser.STRIDE_16,
                    "binev16: locked to 16");
        }

        // Hulu フレーム（16バイト）も検出できる
        {
            List<String> events = new ArrayList<>();
            InputEventParser.Sink sink = (scan, keyCode) -> events.add(scan + "/" + keyCode);
            InputEventParser p = new InputEventParser();
            byte[] hulu = huluFrame16();
            p.feed(hulu, 0, hulu.length, sink);
            check(events.size() == 1 && events.get(0).equals("000c04e6/01e6"),
                    "binev16: Hulu frame -> " + events);
        }

        // 16バイト形式を1バイトずつ流しても判別・検出できる
        {
            List<String> events = new ArrayList<>();
            InputEventParser.Sink sink = (scan, keyCode) -> events.add(scan + "/" + keyCode);
            InputEventParser p = new InputEventParser();
            byte[] nf = netflixFrame16();
            for (int i = 0; i < nf.length; i++) {
                p.feed(nf, i, 1, sink);
            }
            check(events.size() == 1 && events.get(0).equals("000c0547/0247"),
                    "binev16: byte-by-byte feed");
            check(p.detectedStride() == InputEventParser.STRIDE_16,
                    "binev16: byte-by-byte locked to 16");
        }

        // 16バイト形式を7バイトずつ流しても壊れない（2フレーム連続）
        {
            List<String> events = new ArrayList<>();
            InputEventParser.Sink sink = (scan, keyCode) -> events.add(scan + "/" + keyCode);
            InputEventParser p = new InputEventParser();
            byte[] two = concat(netflixFrame16(), huluFrame16());
            for (int i = 0; i < two.length; i += 7) {
                p.feed(two, i, Math.min(7, two.length - i), sink);
            }
            check(events.size() == 2
                    && events.get(0).equals("000c0547/0247")
                    && events.get(1).equals("000c04e6/01e6"),
                    "binev16: 7-byte chunked feed -> " + events);
        }

        // 16バイト形式でも UP は無視される
        {
            List<String> events = new ArrayList<>();
            InputEventParser.Sink sink = (scan, keyCode) -> events.add(scan + "/" + keyCode);
            InputEventParser p = new InputEventParser();
            byte[] upFrame = concat(
                    evRecord16(InputEventParser.EV_MSC, InputEventParser.MSC_SCAN, 0x000c04e6),
                    evRecord16(InputEventParser.EV_KEY, 0x01e6, 0),
                    evRecord16(0, 0, 0));
            p.feed(upFrame, 0, upFrame.length, sink);
            check(events.isEmpty(), "binev16: UP ignored");
            check(p.detectedStride() == InputEventParser.STRIDE_16,
                    "binev16: UP frame locked to 16");
        }

        // 先頭バイトダンプ（16バイト形式の Netflix 先頭レコード）
        {
            InputEventParser p = new InputEventParser();
            InputEventParser.Sink sink = (scan, keyCode) -> { };
            byte[] nf = netflixFrame16();
            p.feed(nf, 0, nf.length, sink);
            check(p.firstBytesHex().startsWith(
                    "7b f1 53 65 55 f8 06 00 04 00 04 00 47 05 0c 00"),
                    "binev16: first bytes hex -> " + p.firstBytesHex());
        }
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
        // PackageManagerService の制限、v2.1/v2.2 で実機確認済み）。
        // v3.0 の無効化はトースト対策として pm hide 方式が第1手段
        // （先に enable で DISABLED_USER を解除してから hide する）。
        // フォールバックは従来の disable-user 方式。
        String pkg = "com.sony.dtv.sonyvendorservice";
        check(GlobalKeys.toggleCommand(pkg, true)
                        .equals("pm enable --user 0 " + pkg + "; pm hide " + pkg),
                "toggle: disable is hide (after clearing disabled-user)");
        check(GlobalKeys.hideCommand(pkg)
                        .equals("pm enable --user 0 " + pkg + "; pm hide " + pkg),
                "toggle: hideCommand");
        check(GlobalKeys.disableUserCommand(pkg)
                        .equals("pm disable-user --user 0 " + pkg),
                "toggle: disableUserCommand fallback");
        check(GlobalKeys.toggleCommand(pkg, false)
                        .equals("pm unhide " + pkg
                                + "; cmd package install-existing --user 0 " + pkg
                                + "; pm enable --user 0 " + pkg),
                "toggle: enable is unhide + install-existing + enable");
        check(GlobalKeys.enableCommand(pkg)
                        .equals("pm unhide " + pkg
                                + "; cmd package install-existing --user 0 " + pkg
                                + "; pm enable --user 0 " + pkg),
                "toggle: enableCommand");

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

        // hidden=true の行は HIDDEN（hide 方式で無効化された状態）。
        // enabled 値より優先して判定し、hidden フラグも結果に残る。
        String dumpHiddenPkg = "Packages:\n"
                + "  Package [com.sony.dtv.sonyvendorservice] (abc):\n"
                + "    User 0: ceDataInode=1 installed=true hidden=true enabled=0\n";
        GlobalKeys.PackageStateResult hidden = GlobalKeys.verifyPackageState(dumpHiddenPkg);
        check(hidden.status == GlobalKeys.PackageState.HIDDEN,
                "pkgstate: hidden=true is HIDDEN");
        check(hidden.hidden, "pkgstate: hidden flag kept");
        check(hidden.enabledValue == 0, "pkgstate: hidden keeps enabled value");
        // hidden と DISABLED_USER が両方立っていても HIDDEN を優先する
        String dumpHiddenDisabled = dumpHiddenPkg.replace("enabled=0", "enabled=3");
        check(GlobalKeys.verifyPackageState(dumpHiddenDisabled).status
                == GlobalKeys.PackageState.HIDDEN,
                "pkgstate: hidden wins over enabled=3");
        // installed=false の行は NOT_INSTALLED_USER（pm uninstall --user 0 の
        // 状態）。enabled 値より優先して判定する。
        String dumpUninstalled = "Packages:\n"
                + "  Package [com.sony.dtv.sonyvendorservice] (abc):\n"
                + "    User 0: ceDataInode=0 installed=false hidden=false enabled=0\n";
        GlobalKeys.PackageStateResult un = GlobalKeys.verifyPackageState(dumpUninstalled);
        check(un.status == GlobalKeys.PackageState.NOT_INSTALLED_USER,
                "pkgstate: installed=false is NOT_INSTALLED_USER");
        check(GlobalKeys.isDisabledLike(GlobalKeys.PackageState.NOT_INSTALLED_USER),
                "pkgstate: isDisabledLike NOT_INSTALLED_USER");
        // コマンド文字列
        check(GlobalKeys.uninstallUserCommand("com.x")
                        .equals("pm uninstall --user 0 com.x"),
                "pkgstate: uninstall-user command");
        check(GlobalKeys.enableCommand("com.x").contains("install-existing"),
                "pkgstate: enable command restores uninstalled package");
        // isDisabledLike: 無効化とみなせる状態のみ true
        check(GlobalKeys.isDisabledLike(GlobalKeys.PackageState.DISABLED_USER),
                "pkgstate: isDisabledLike DISABLED_USER");
        check(GlobalKeys.isDisabledLike(GlobalKeys.PackageState.HIDDEN),
                "pkgstate: isDisabledLike HIDDEN");
        check(!GlobalKeys.isDisabledLike(GlobalKeys.PackageState.ENABLED_OR_DEFAULT),
                "pkgstate: isDisabledLike ENABLED_OR_DEFAULT is false");
        check(!GlobalKeys.isDisabledLike(GlobalKeys.PackageState.NOT_FOUND),
                "pkgstate: isDisabledLike NOT_FOUND is false");
        check(!GlobalKeys.isDisabledLike(GlobalKeys.PackageState.UNKNOWN),
                "pkgstate: isDisabledLike UNKNOWN is false");

        check(GlobalKeys.verifyPackageState("まったく関係ない出力").status
                == GlobalKeys.PackageState.UNKNOWN, "pkgstate: unknown on garbage");
        check(GlobalKeys.verifyPackageState(null).status
                == GlobalKeys.PackageState.UNKNOWN, "pkgstate: unknown on null");

        // パッケージ自体が存在しないケースは NOT_FOUND として区別する
        // （グローバルキー表が実在しないパッケージを指している行。
        //  X90J では com.sony.dtv.scrums.action がこれに当たった）。
        // dumpsys の出力が空の場合:
        check(GlobalKeys.verifyPackageState("").status
                == GlobalKeys.PackageState.NOT_FOUND, "pkgstate: not found on empty");
        check(GlobalKeys.verifyPackageState("  \n").status
                == GlobalKeys.PackageState.NOT_FOUND, "pkgstate: not found on blank");
        // "Unable to find package" を含む場合:
        GlobalKeys.PackageStateResult nf = GlobalKeys.verifyPackageState(
                "Unable to find package: com.sony.dtv.scrums.action\n");
        check(nf.status == GlobalKeys.PackageState.NOT_FOUND,
                "pkgstate: not found on unable-to-find");
        check(nf.excerpt.contains("com.sony.dtv.scrums.action"),
                "pkgstate: not found excerpt keeps the line");
    }

    // ---------- キーコード名称 ----------

    static void testKeyNames() {
        // 実機で確認済みのコード: Netflix = KEY_ASSISTANT (0x247)、
        // YouTube = KEY_FN_RIGHT_SHIFT (0x1e5)
        check(KeyNames.defaultName("0247").equals("ASSISTANT"),
                "keynames: 0247 is ASSISTANT");
        check(KeyNames.defaultName("01e5").equals("FN_RIGHT_SHIFT"),
                "keynames: 01e5 is FN_RIGHT_SHIFT");
        check(KeyNames.defaultName("009e").equals("BACK"),
                "keynames: 009e is BACK");
        // 名称表にないコード（Hulu の 0x1e6 など）はコード表記にする
        check(KeyNames.defaultName("01e6").equals("KEY_01E6"),
                "keynames: unknown code falls back to KEY_XXXX");
        check(KeyNames.defaultName("01ed").equals("KEY_01ED"),
                "keynames: fallback is uppercase hex");
        check(KeyNames.defaultName("").equals(""), "keynames: empty");
        check(KeyNames.defaultName(null).equals(""), "keynames: null");
        check(KeyNames.defaultName("zzzz").equals(""), "keynames: garbage");

        // pm list packages -u の出力判定（hidden の補助判定用）
        check(GlobalKeys.listOutputContainsPackage(
                        "package:com.sony.dtv.sonyvendorservice\n",
                        "com.sony.dtv.sonyvendorservice"),
                "listpkgs: exact line matches");
        check(!GlobalKeys.listOutputContainsPackage(
                        "package:com.sony.dtv.sonyvendorservice2\n",
                        "com.sony.dtv.sonyvendorservice"),
                "listpkgs: prefix-only does not match");
        check(!GlobalKeys.listOutputContainsPackage("", "com.x"),
                "listpkgs: empty output");
        check(!GlobalKeys.listOutputContainsPackage(null, "com.x"),
                "listpkgs: null output");
    }

    // ---------- トースト発生元調査 ----------

    // ---------- サービスボタンのスキャンコード判定 ----------

    static void testServiceButtons() {
        // 実機で測定した 8 ボタン分すべてがサービスボタンとして判定される
        String[] scans = {
                "000c04e6", "000c0547", "000c04e8", "000c04ea",
                "000c04e7", "000c04e9", "000c04e5", "000c04ed",
        };
        for (String s : scans) {
            check(ServiceButtons.isServiceScan(s), "service scan: " + s);
        }
        check(!ServiceButtons.isServiceScan("000c0224"),
                "service scan: BACK is not a service button");
        check(!ServiceButtons.isServiceScan("00000000"),
                "service scan: zero is not a service button");
        check(!ServiceButtons.isServiceScan(null),
                "service scan: null is false");
        check(ServiceButtons.isServiceScan("000C04E6"),
                "service scan: uppercase also matches");
        // スキャンコード ↔ 標準アプリの対応（起床時の推測上書きで使う）
        check("jp.happyon.android".equals(
                ServiceButtons.stockPackageForScan("000c04e6")),
                "service scan: Hulu scan -> package");
        check("000c04e6".equals(
                ServiceButtons.scanForStockPackage("jp.happyon.android")),
                "service scan: Hulu package -> scan");
        check("000c0547".equals(
                ServiceButtons.scanForStockPackage("com.netflix.ninja")),
                "service scan: Netflix package -> scan");
        check(ServiceButtons.stockPackageForScan("000c0224") == null,
                "service scan: unknown scan has no package");
        check(ServiceButtons.scanForStockPackage("com.example.app") == null,
                "service scan: unknown package has no scan");
        check(ServiceButtons.scanForStockPackage(null) == null,
                "service scan: null package");
    }

    static void testInputDevices() {
        // /proc/bus/input/devices のサンプル: リモコン(event4)・赤外線(event2)・
        // キーボード(EV_MSCなし)・タッチ(EV_KEYなし)・名前なし
        String proc =
                "I: Bus=0019 Vendor=0000 Product=0000 Version=0000\n"
                + "N: Name=\"gpio-keys\"\n"
                + "H: Handlers=kbd event0 \n"
                + "B: EV=3\n"
                + "B: KEY=400000000 0 0 0 0\n"
                + "\n"
                + "I: Bus=0019 Vendor=0000 Product=0000 Version=0000\n"
                + "N: Name=\"Sony IR Receiver\"\n"
                + "H: Handlers=kbd event2 \n"
                + "B: EV=100013\n"
                + "B: MSC=10\n"
                + "\n"
                + "I: Bus=0005 Vendor=054c Product=0cd5 Version=0001\n"
                + "N: Name=\"Sony TV Remote\"\n"
                + "H: Handlers=kbd event4 \n"
                + "B: EV=120013\n"
                + "B: MSC=10\n"
                + "\n"
                + "I: Bus=0003 Vendor=0000 Product=0000 Version=0000\n"
                + "N: Name=\"touchscreen\"\n"
                + "H: Handlers=event5 \n"
                + "B: EV=9\n"
                + "\n"
                + "I: Bus=0005 Vendor=054c Product=0cd5 Version=0001\n"
                + "N: Name=\"Sony TV Remote\"\n"
                + "H: Handlers=kbd event9 \n"
                + "B: EV=120013\n"
                + "B: MSC=10\n";
        java.util.List<InputDevices.Candidate> c =
                InputDevices.parseCandidates(proc);
        // EV_KEY+EV_MSC を持つのは event2 / event4 / event9。event4 が先頭
        check(c.size() == 3, "inputdev: candidate count");
        check(c.get(0).node.equals("/dev/input/event4"),
                "inputdev: event4 first");
        check(c.get(1).node.equals("/dev/input/event2"),
                "inputdev: then ascending (event2)");
        check(c.get(2).node.equals("/dev/input/event9"),
                "inputdev: then ascending (event9)");
        check(c.get(0).name.equals("Sony TV Remote"),
                "inputdev: name parsed");
        check(InputDevices.summarize(c).startsWith("event4(Sony TV Remote),"),
                "inputdev: summary");
        check(InputDevices.parseCandidates("").isEmpty(),
                "inputdev: empty");
        check(InputDevices.parseCandidates(null).isEmpty(),
                "inputdev: null");
        check(InputDevices.parseCandidates("garbage\n\nmore garbage").isEmpty(),
                "inputdev: garbage");
        // EV が複数ワードでも下位ワードで判定できる
        String multiWord =
                "N: Name=\"x\"\n"
                + "H: Handlers=event7 \n"
                + "B: EV=1 120013\n";
        check(InputDevices.parseCandidates(multiWord).size() == 1,
                "inputdev: multi-word EV bitmap");
    }

    static void testForegroundApp() {
        String dump =
                "  mCurrentFocus=Window{1a2b3c u0 jp.happyon.android/"
                        + "jp.happyon.android.MainActivity}\n"
                + "  mFocusedApp=ActivityRecord{4d5e6f u0 jp.happyon.android/"
                        + ".MainActivity t42}\n";
        check("jp.happyon.android".equals(ForegroundApp.parse(dump)),
                "foreground: mCurrentFocus");
        String onlyFocused =
                "  mCurrentFocus=null\n"
                + "  mFocusedApp=ActivityRecord{4d5e6f u0 com.netflix.ninja/"
                        + ".MainActivity t42}\n";
        check("com.netflix.ninja".equals(ForegroundApp.parse(onlyFocused)),
                "foreground: falls back to mFocusedApp");
        check(ForegroundApp.parse("  mCurrentFocus=null\n") == null,
                "foreground: null focus");
        check(ForegroundApp.parse("") == null, "foreground: empty");
        check(ForegroundApp.parse(null) == null, "foreground: null");
        check(ForegroundApp.parse("garbage") == null, "foreground: garbage");
    }

    static void testReconnectPolicy() {
        // 通常時: 1秒から倍々、最大5秒
        check(ReconnectPolicy.nextNormalMs(0) == 1_000, "reconnect: normal initial");
        check(ReconnectPolicy.nextNormalMs(1_000) == 2_000, "reconnect: normal doubles");
        check(ReconnectPolicy.nextNormalMs(4_000) == 5_000, "reconnect: normal capped");
        check(ReconnectPolicy.nextNormalMs(5_000) == 5_000, "reconnect: normal stays capped");
        // 待機中: 5秒から倍々、最大5分
        check(ReconnectPolicy.nextStandbyMs(0) == 5_000, "reconnect: standby initial");
        check(ReconnectPolicy.nextStandbyMs(5_000) == 10_000, "reconnect: standby doubles");
        check(ReconnectPolicy.nextStandbyMs(160_000) == 300_000, "reconnect: standby capped");
        check(ReconnectPolicy.nextStandbyMs(300_000) == 300_000, "reconnect: standby stays capped");
        // 一晩（7時間）待機しても接続試行は数十回程度に収まる
        long total = 0;
        long cur = 0;
        int attempts = 0;
        while (total < 7L * 60 * 60 * 1000) {
            cur = ReconnectPolicy.nextStandbyMs(cur);
            total += cur;
            attempts++;
        }
        check(attempts < 100, "reconnect: overnight attempts bounded (" + attempts + ")");
        // 待機バックオフは画面OFFかつ許可待ちでないときだけ
        check(ReconnectPolicy.shouldUseStandbyBackoff(false, false),
                "reconnect: standby when screen off");
        check(!ReconnectPolicy.shouldUseStandbyBackoff(true, false),
                "reconnect: no standby when screen on");
        check(!ReconnectPolicy.shouldUseStandbyBackoff(false, true),
                "reconnect: no standby during auth wait");
    }

    static void testToastHunt() {
        String dump =
                "Window #0 Window{aaa u0 com.example.app/com.example.app.MainActivity}:\n"
                + "  mDisplayId=0 rootTaskId=1\n"
                + "  mOwnerUid=10123 mShowToOwnerOnly=false\n"
                + "Window #1 Window{bbb u0 Toast}:\n"
                + "  mDisplayId=0 rootTaskId=0\n"
                + "  mOwnerUid=1000 mShowToOwnerOnly=true\n"
                + "Window #2 Window{ccc u0 Toast}:\n"
                + "  mOwnerUid=10150 mShowToOwnerOnly=false\n";
        java.util.List<Integer> uids = ToastHunt.findToastOwnerUids(dump);
        check(uids.size() == 2 && uids.get(0) == 1000 && uids.get(1) == 10150,
                "toasthunt: only toast window uids, in order");
        check(ToastHunt.findToastOwnerUids("").isEmpty(), "toasthunt: empty");
        check(ToastHunt.findToastOwnerUids(null).isEmpty(), "toasthunt: null");
        // Toast ブロック以外の mOwnerUid は拾わない
        check(ToastHunt.findToastOwnerUids(
                "Window #0 Window{x u0 com.a/.A}:\n  mOwnerUid=1000\n").isEmpty(),
                "toasthunt: non-toast window ignored");

        String list = "package:com.a uid:1000\n"
                + "package:com.b uid:10123\n"
                + "package:com.c uid:1000\n";
        check(ToastHunt.packagesForUid(list, 1000).equals("com.a, com.c"),
                "toasthunt: shared uid returns all packages");
        check(ToastHunt.packagesForUid(list, 10123).equals("com.b"),
                "toasthunt: single package");
        check(ToastHunt.packagesForUid(list, 9999).equals(""),
                "toasthunt: unknown uid");
        check(ToastHunt.packagesForUid(null, 1000).equals(""),
                "toasthunt: null list");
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
                // adbd と同じ検証方式（DigestInfo + NONEwithRSA）
                Signature v = Signature.getInstance("NONEwithRSA");
                v.initVerify(pubKey);
                v.update(AdbKey.digestInfo(token));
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
                                if (dest.contains("pm hide")) {
                                    body = "Package {com.sony.dtv.sonyvendorservice}"
                                            + " new state: hidden\n";
                                    rc = 0;
                                } else if (dest.contains("pm disable-user")) {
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
        // モックは署名を1回拒否して公開鍵の流れに入るため、記録が残るはず
        check(conn.authUsedPublicKey(), "mock: public-key auth path recorded");

        String out = conn.execAndWait("echo hello", 5000);
        check("hello\n".equals(out), "mock: exec echo -> " + String.valueOf(out).trim());

        // マーカー方式 exec: 正常系（終了コード 0、マーカー行は出力に含めない）
        AdbConnection.ExecResult r1 = conn.execMarked(
                GlobalKeys.toggleCommand("com.sony.dtv.sonyvendorservice", true), 5000);
        check(r1.markerSeen && r1.exitCode == 0, "mock: execMarked marker+rc0");
        check(r1.output.contains("new state: hidden") && !r1.output.contains("__TVBR_RC_"),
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
