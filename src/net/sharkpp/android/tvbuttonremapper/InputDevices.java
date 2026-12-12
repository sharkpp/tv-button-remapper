package net.sharkpp.android.tvbuttonremapper;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * /proc/bus/input/devices の解析。リモコンの入力デバイスノード
 * （/dev/input/eventN）を動的に探すために使う。
 *
 * 背景: 長時間の待機後に起床すると、固定していた /dev/input/event4 への
 * `cat` が即終了して接続がフラッピングし、キー押下が見えなくなる
 * ことが実機で確認された（BLE リモコンの再接続でノードが消える／
 * 番号が変わるためと推測）。そのため、キー（EV_KEY）とスキャンコード
 * （EV_MSC）を出すデバイスを候補として列挙し、候補すべてを監視する。
 * Android 依存なし（JVM 単体テスト可能）。
 */
public final class InputDevices {

    /** EV_KEY のビット（input-event-codes.h: EV_KEY=0x01）。 */
    private static final long EV_KEY_BIT = 1L << 1;
    /** EV_MSC のビット（EV_MSC=0x04）。MSC_SCAN はこの種別で届く。 */
    private static final long EV_MSC_BIT = 1L << 4;

    private static final Pattern HANDLERS_EVENT =
            Pattern.compile("\\bevent(\\d+)\\b");
    private static final Pattern NAME_LINE =
            Pattern.compile("^N: Name=\"(.*)\"$");

    private InputDevices() {
    }

    /** 候補デバイス1件（ノードパスと名前）。 */
    public static final class Candidate {
        public final String node; // 例: /dev/input/event4
        public final String name; // 例: Sony ... Remote（不明なら空）

        Candidate(String node, String name) {
            this.node = node;
            this.name = name;
        }
    }

    /**
     * EV_KEY と EV_MSC の両方を持つデバイスを候補として返す。
     * 並びは event4 を先頭に、残りは番号の昇順
     * （従来の固定ノードを優先しつつ、番号が変わっても拾えるように）。
     * 解析できない入力では空リスト。
     */
    public static List<Candidate> parseCandidates(String procBusInputDevices) {
        List<Candidate> out = new ArrayList<>();
        if (procBusInputDevices == null || procBusInputDevices.isEmpty()) {
            return out;
        }
        String name = "";
        String node = null;
        long ev = 0;
        // ブロックは空行区切り。末尾ブロックも拾うため空行を足して走査する
        // （split の末尾空要素を残すため limit=-1）。
        String[] lines = (procBusInputDevices + "\n\n").split("\n", -1);
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) {
                if (node != null && (ev & EV_KEY_BIT) != 0 && (ev & EV_MSC_BIT) != 0) {
                    out.add(new Candidate(node, name));
                }
                name = "";
                node = null;
                ev = 0;
                continue;
            }
            Matcher nm = NAME_LINE.matcher(line);
            if (nm.matches()) {
                name = nm.group(1);
            } else if (line.startsWith("H: Handlers=")) {
                Matcher hm = HANDLERS_EVENT.matcher(line);
                if (hm.find()) {
                    node = "/dev/input/event" + hm.group(1);
                }
            } else if (line.startsWith("B: EV=")) {
                ev = parseEvBitmap(line.substring("B: EV=".length()).trim());
            }
        }
        out.sort((a, b) -> {
            boolean aPref = a.node.endsWith("/event4");
            boolean bPref = b.node.endsWith("/event4");
            if (aPref != bPref) return aPref ? -1 : 1;
            return nodeNumber(a.node) - nodeNumber(b.node);
        });
        return out;
    }

    private static int nodeNumber(String node) {
        try {
            return Integer.parseInt(node.substring(node.lastIndexOf("event") + 5));
        } catch (Exception e) {
            return Integer.MAX_VALUE;
        }
    }

    /**
     * "B: EV=" の値（16進ビットマスク）を long にする。
     * ビット数が多いデバイスでは空白区切りで複数ワードになるが、
     * EV_KEY / EV_MSC は下位ワードにあるため最後のワードだけ見る。
     */
    private static long parseEvBitmap(String value) {
        if (value == null || value.isEmpty()) return 0;
        String[] words = value.split("\\s+");
        try {
            return Long.parseUnsignedLong(words[words.length - 1], 16);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** イベント履歴・診断表示用の短い要約（例: "event4(Sony Remote),event9(...)"）。 */
    public static String summarize(List<Candidate> candidates) {
        StringBuilder sb = new StringBuilder();
        for (Candidate c : candidates) {
            if (sb.length() > 0) sb.append(',');
            sb.append(c.node.substring("/dev/input/".length()));
            if (c.name != null && !c.name.isEmpty()) {
                sb.append('(').append(c.name).append(')');
            }
        }
        return sb.toString();
    }
}
