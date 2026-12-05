package net.sharkpp.android.tvbuttonremapper.adb;

/**
 * `/dev/input/eventX` のバイナリ出力を直接パースする。
 * `cat /dev/input/event4` のストリームを受け取り、input_event レコード
 * （arm64: 24バイト = sec(8) + usec(8) + type(2) + code(2) + value(4)、
 * リトルエンディアン）を切り出して MSC_SCAN と対になる EV_KEY DOWN を検出する。
 *
 * v2.3 までは `getevent -l` のテキスト出力を使っていたが、ADB の shell:
 * ストリーム（PTY なし＝パイプ）では getevent の標準出力がブロック
 * バッファリングされ、まばらなキーイベントがいつまでも届かなかった
 * （ワンショットコマンドはプロセス終了時にフラッシュされるため正常だった）。
 * cat は読み取ったチャンクをそのまま書き出すため、この問題を回避できる。
 *
 * Android 依存なし（JVM単体テスト可能）。feed はリーダースレッドからのみ呼ぶこと。
 * レコード境界がストリームのチャンク境界と一致しない前提で内部バッファを持つ。
 */
public final class InputEventParser {

    public interface Sink {
        /** scanCode は "000c04e6" 形式（8桁16進小文字）、keyCode は "01e6" 形式（4桁16進）。 */
        void onKeyDown(String scanCode, String keyCode);
    }

    public static final int RECORD_SIZE = 24;

    public static final int EV_KEY = 0x01;
    public static final int EV_MSC = 0x04;
    public static final int MSC_SCAN = 0x04;

    private final byte[] record = new byte[RECORD_SIZE];
    private int filled = 0;
    private boolean hasPendingScan = false;
    private int pendingScan = 0;

    public void feed(byte[] data, int off, int len, Sink sink) {
        int i = off;
        int end = off + len;
        while (i < end) {
            int take = Math.min(RECORD_SIZE - filled, end - i);
            System.arraycopy(data, i, record, filled, take);
            filled += take;
            i += take;
            if (filled == RECORD_SIZE) {
                filled = 0;
                handleRecord(sink);
            }
        }
    }

    private void handleRecord(Sink sink) {
        int type = u16(16);
        int code = u16(18);
        int value = s32(20);
        if (type == EV_MSC && code == MSC_SCAN) {
            pendingScan = value;
            hasPendingScan = true;
        } else if (type == EV_KEY && value == 1 && hasPendingScan) {
            // value: 0=UP, 1=DOWN, 2=長押しリピート。DOWN のみ拾う。
            sink.onKeyDown(hex(pendingScan, 8), hex(code, 4));
            hasPendingScan = false;
        }
    }

    private int u16(int off) {
        return (record[off] & 0xff) | ((record[off + 1] & 0xff) << 8);
    }

    private int s32(int off) {
        return (record[off] & 0xff)
                | ((record[off + 1] & 0xff) << 8)
                | ((record[off + 2] & 0xff) << 16)
                | ((record[off + 3] & 0xff) << 24);
    }

    private static String hex(int value, int width) {
        String s = Integer.toHexString(value);
        StringBuilder sb = new StringBuilder(width);
        for (int i = s.length(); i < width; i++) sb.append('0');
        sb.append(s);
        return sb.toString();
    }
}
