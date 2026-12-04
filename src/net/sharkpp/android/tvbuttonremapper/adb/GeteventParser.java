package net.sharkpp.android.tvbuttonremapper.adb;

/**
 * `getevent -l` の出力を解析し、MSC_SCAN と対になる EV_KEY DOWN を検出する。
 * 行形式の例（実機 XRJ-55X90J）:
 *   /dev/input/event4: EV_MSC       MSC_SCAN             000c04e6
 *   /dev/input/event4: EV_KEY       KEY_FN_RIGHT_SHIFT   DOWN
 * Android 依存なし（JVM単体テスト可能）。feed はリーダースレッドからのみ呼ぶこと。
 */
public final class GeteventParser {

    public interface Sink {
        void onKeyDown(String scanCode, String keyName);
    }

    private final StringBuilder lineBuf = new StringBuilder();
    private String pendingScan = null;

    public void feed(byte[] data, int off, int len, Sink sink) {
        for (int i = off; i < off + len; i++) {
            char c = (char) (data[i] & 0xff);
            if (c == '\n') {
                handleLine(lineBuf.toString(), sink);
                lineBuf.setLength(0);
            } else if (c != '\r') {
                lineBuf.append(c);
            }
        }
    }

    /** テスト用: 1行を直接処理する。 */
    public void feedLine(String line, Sink sink) {
        handleLine(line, sink);
    }

    private void handleLine(String line, Sink sink) {
        if (line == null || line.isEmpty()) return;
        String[] tok = line.trim().split("\\s+");
        // tok[0] は "/dev/input/event4:" のようなデバイス名
        for (int i = 1; i < tok.length; i++) {
            if ("MSC_SCAN".equals(tok[i])) {
                if (i + 1 < tok.length) pendingScan = tok[i + 1];
                return;
            }
            if ("EV_KEY".equals(tok[i])) {
                if (i + 2 < tok.length) {
                    String keyName = tok[i + 1];
                    String value = tok[i + 2];
                    if ("DOWN".equals(value) && pendingScan != null) {
                        sink.onKeyDown(pendingScan, keyName);
                    }
                }
                return;
            }
        }
    }
}
