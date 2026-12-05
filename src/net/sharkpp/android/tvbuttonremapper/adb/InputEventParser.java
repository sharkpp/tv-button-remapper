package net.sharkpp.android.tvbuttonremapper.adb;

/**
 * `/dev/input/eventX` のバイナリ出力を直接パースする。
 * `cat /dev/input/event4` のストリームを受け取り、input_event レコードを
 * 切り出して MSC_SCAN と対になる EV_KEY DOWN を検出する。
 *
 * v2.3 までは `getevent -l` のテキスト出力を使っていたが、ADB の shell:
 * ストリーム（PTY なし＝パイプ）では getevent の標準出力がブロック
 * バッファリングされ、まばらなキーイベントがいつまでも届かなかった
 * （ワンショットコマンドはプロセス終了時にフラッシュされるため正常だった）。
 * cat は読み取ったチャンクをそのまま書き出すため、この問題を回避できる。
 *
 * レコード長は 16 バイトと 24 バイトの2通りがあり得る:
 * - 24 バイト: 64 ビットネイティブ（timeval = sec(8) + usec(8)）
 * - 16 バイト: 32 ビットプロセスが evdev を読んだ場合。カーネルの compat
 *   変換により timeval が sec(4) + usec(4) に詰められて届く
 *   （type(2) + code(2) + value(4) は共通）
 * X90J では v2.4（24 バイト固定）で「バイトは流れるのに検出 0 件」だった
 * ため、この TV のユーザースペースは 32 ビットで 16 バイトレコードが
 * 届いている可能性が高い。そこで v2.5 ではストリーム開始直後のバッファで
 * 両ストライドを試行し、健全性スコア（type が既知の範囲 0..4 に収まる
 * レコードが先頭から連続する数）が高い方にロックしてからパースする。
 * ロック前に届いたバイトも破棄せず、ロック後にまとめてパースするので
 * 最初のキー押下も取りこぼさない。
 *
 * Android 依存なし（JVM単体テスト可能）。feed はリーダースレッドからのみ呼ぶこと。
 * レコード境界がストリームのチャンク境界と一致しない前提で内部バッファを持つ。
 */
public final class InputEventParser {

    public interface Sink {
        /** scanCode は "000c04e6" 形式（8桁16進小文字）、keyCode は "01e6" 形式（4桁16進）。 */
        void onKeyDown(String scanCode, String keyCode);
    }

    /** 32 ビット compat レコード長（timeval 8 バイト）。 */
    public static final int STRIDE_16 = 16;
    /** 64 ビットネイティブなレコード長（timeval 16 バイト）。 */
    public static final int STRIDE_24 = 24;

    public static final int EV_KEY = 0x01;
    public static final int EV_MSC = 0x04;
    public static final int MSC_SCAN = 0x04;

    /** 健全とみなす type の上限（EV_SYN=0 .. EV_MSC=4）。 */
    private static final int TYPE_MAX_KNOWN = 0x04;
    /** ロックに必要な「先頭から連続する健全レコード」の最小数。 */
    private static final int LOCK_MIN_SANE = 3;
    /** 判別を試行し始める最小バッファ量。 */
    private static final int DETECT_MIN_BYTES = 32;
    /** ここまで溜まっても決まらなければスコアで強制決定する。 */
    private static final int FORCE_DECIDE_BYTES = 480;
    /** 診断表示用に保持する先頭バイト数。 */
    private static final int HEAD_BYTES = 32;

    private byte[] buf = new byte[1024];
    private int bufLen = 0;
    /** 確定したレコード長。0 = 未確定。 */
    private int stride = 0;

    private final byte[] head = new byte[HEAD_BYTES];
    private int headLen = 0;

    private boolean hasPendingScan = false;
    private int pendingScan = 0;

    /** 確定したレコード長（16 / 24）。未確定なら 0。 */
    public int detectedStride() {
        return stride;
    }

    /** 受信した先頭最大32バイトの16進ダンプ（診断用、スペース区切り小文字）。 */
    public String firstBytesHex() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < headLen; i++) {
            if (i > 0) sb.append(' ');
            int b = head[i] & 0xff;
            sb.append(Character.forDigit(b >> 4, 16));
            sb.append(Character.forDigit(b & 0xf, 16));
        }
        return sb.toString();
    }

    public void feed(byte[] data, int off, int len, Sink sink) {
        if (headLen < HEAD_BYTES) {
            int take = Math.min(HEAD_BYTES - headLen, len);
            System.arraycopy(data, off, head, headLen, take);
            headLen += take;
        }
        ensureCapacity(bufLen + len);
        System.arraycopy(data, off, buf, bufLen, len);
        bufLen += len;
        if (stride == 0) {
            tryDetect();
        }
        if (stride > 0) {
            parseAvailable(sink);
        }
    }

    /**
     * 16 / 24 両ストライドで先頭からパースを試行し、type が既知の範囲に
     * 収まるレコードが連続する数が多い方にロックする。正しいストライド
     * では全レコードが健全になる一方、誤ったストライドでは2レコード目
     * 以降でタイムスタンプのバイト列を type と誤読してほぼ確実に範囲外に
     * なるため、少数レコードでも判別できる。
     */
    private void tryDetect() {
        if (bufLen < DETECT_MIN_BYTES) return;
        int sane16 = consecutiveSane(STRIDE_16);
        int sane24 = consecutiveSane(STRIDE_24);
        if (sane16 >= LOCK_MIN_SANE && sane16 > sane24) {
            stride = STRIDE_16;
            return;
        }
        if (sane24 >= LOCK_MIN_SANE && sane24 > sane16) {
            stride = STRIDE_24;
            return;
        }
        if (bufLen >= FORCE_DECIDE_BYTES) {
            // ここまで溜まっても決まらない場合の強制決定:
            // 連続 sane 数 → sane 総数の順で比較し、完全同点なら従来の 24。
            if (sane16 != sane24) {
                stride = sane16 > sane24 ? STRIDE_16 : STRIDE_24;
            } else {
                int tot16 = totalSane(STRIDE_16);
                int tot24 = totalSane(STRIDE_24);
                stride = tot16 > tot24 ? STRIDE_16 : STRIDE_24;
            }
        }
    }

    /** 先頭から連続して type が既知の範囲に収まるレコード数。 */
    private int consecutiveSane(int s) {
        int n = bufLen / s;
        int count = 0;
        while (count < n && isSaneType(typeAt(count * s, s))) count++;
        return count;
    }

    /** バッファ内の全レコードのうち type が既知の範囲に収まる数。 */
    private int totalSane(int s) {
        int n = bufLen / s;
        int count = 0;
        for (int i = 0; i < n; i++) {
            if (isSaneType(typeAt(i * s, s))) count++;
        }
        return count;
    }

    private static boolean isSaneType(int type) {
        return type >= 0 && type <= TYPE_MAX_KNOWN;
    }

    /** レコード先頭オフセット recOff（ストライド s）における type 値。 */
    private int typeAt(int recOff, int s) {
        int o = recOff + (s - 8); // timeval の直後が type
        return (buf[o] & 0xff) | ((buf[o + 1] & 0xff) << 8);
    }

    /** ロック済みストライドで、揃っているレコードをすべて処理する。 */
    private void parseAvailable(Sink sink) {
        int typeOff = stride - 8;
        int codeOff = stride - 6;
        int valueOff = stride - 4;
        int pos = 0;
        while (bufLen - pos >= stride) {
            int type = u16(pos + typeOff);
            int code = u16(pos + codeOff);
            int value = s32(pos + valueOff);
            if (type == EV_MSC && code == MSC_SCAN) {
                pendingScan = value;
                hasPendingScan = true;
            } else if (type == EV_KEY && value == 1 && hasPendingScan) {
                // value: 0=UP, 1=DOWN, 2=長押しリピート。DOWN のみ拾う。
                sink.onKeyDown(hex(pendingScan, 8), hex(code, 4));
                hasPendingScan = false;
            }
            pos += stride;
        }
        if (pos > 0) {
            System.arraycopy(buf, pos, buf, 0, bufLen - pos);
            bufLen -= pos;
        }
    }

    private void ensureCapacity(int need) {
        if (need <= buf.length) return;
        int cap = buf.length;
        while (cap < need) cap *= 2;
        byte[] nb = new byte[cap];
        System.arraycopy(buf, 0, nb, 0, bufLen);
        buf = nb;
    }

    private int u16(int off) {
        return (buf[off] & 0xff) | ((buf[off + 1] & 0xff) << 8);
    }

    private int s32(int off) {
        return (buf[off] & 0xff)
                | ((buf[off + 1] & 0xff) << 8)
                | ((buf[off + 2] & 0xff) << 16)
                | ((buf[off + 3] & 0xff) << 24);
    }

    private static String hex(int value, int width) {
        String s = Integer.toHexString(value);
        StringBuilder sb = new StringBuilder(width);
        for (int i = s.length(); i < width; i++) sb.append('0');
        sb.append(s);
        return sb.toString();
    }
}
