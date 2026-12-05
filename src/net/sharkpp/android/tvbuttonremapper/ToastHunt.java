package net.sharkpp.android.tvbuttonremapper;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * トーストの発生元を特定するための補助（純粋ロジック、単体テスト対象）。
 *
 * Android のトースト表示ウィンドウは、トーストを出したアプリ（または
 * システム）のプロセスが作る。`dumpsys window windows` には Toast
 * ウィンドウの所有者 uid（mOwnerUid）が出るため、そこから発生元の
 * パッケージを逆引きできる。
 */
public final class ToastHunt {

    private ToastHunt() {
    }

    /**
     * `dumpsys window windows` の出力から、Toast ウィンドウの
     * 所有者 uid を重複なく抽出する。
     * ウィンドウ見出し行（"Window #" を含む行）に "Toast" が含まれる
     * ブロックを対象に、そのブロック内の最初の mOwnerUid を取る。
     */
    public static List<Integer> findToastOwnerUids(String dump) {
        LinkedHashSet<Integer> uids = new LinkedHashSet<>();
        if (dump == null) return new ArrayList<>(uids);
        boolean inToastBlock = false;
        boolean uidTaken = false;
        for (String raw : dump.split("\n")) {
            String line = raw.trim();
            if (line.contains("Window #")) {
                inToastBlock = line.contains("Toast");
                uidTaken = false;
                continue;
            }
            if (inToastBlock && !uidTaken) {
                int i = line.indexOf("mOwnerUid=");
                if (i >= 0) {
                    String rest = line.substring(i + "mOwnerUid=".length());
                    int j = 0;
                    while (j < rest.length() && Character.isDigit(rest.charAt(j))) j++;
                    if (j > 0) {
                        try {
                            uids.add(Integer.parseInt(rest.substring(0, j)));
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    uidTaken = true;
                }
            }
        }
        return new ArrayList<>(uids);
    }

    /**
     * `pm list packages -U` の出力（"package:<pkg> uid:<uid>" 形式の行）
     * から、指定 uid のパッケージ名をカンマ区切りで返す。無ければ ""。
     * sharedUserId で複数パッケージが同じ uid を持つ場合は全部返す。
     */
    public static String packagesForUid(String listOutput, int uid) {
        if (listOutput == null) return "";
        String suffix = " uid:" + uid;
        StringBuilder sb = new StringBuilder();
        for (String raw : listOutput.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("package:") && line.endsWith(suffix)) {
                String pkg = line.substring("package:".length(),
                        line.length() - suffix.length()).trim();
                if (!pkg.isEmpty()) {
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(pkg);
                }
            }
        }
        return sb.toString();
    }
}
