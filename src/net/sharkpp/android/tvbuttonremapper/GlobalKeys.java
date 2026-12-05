package net.sharkpp.android.tvbuttonremapper;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * グローバルキー表（dumpsys window policy）と、パッケージの
 * 有効／無効状態（dumpsys package）の解析ユーティリティ。
 * Android 依存なし（JVM 単体テスト対象）。
 */
public final class GlobalKeys {

    private GlobalKeys() {
    }

    /**
     * dumpsys window policy の行
     * "KEYCODE_X=pkg/class,dispatchWhenNonInteractive=false" を抽出し、
     * [keyName, 正規化済みコンポーネント名] のリストを返す。
     */
    public static List<String[]> parse(String content) {
        List<String[]> out = new ArrayList<>();
        if (content == null) return out;
        for (String line : content.split("\n")) {
            line = line.trim();
            int eq = line.indexOf('=');
            if (eq < 0) continue;
            String key = line.substring(0, eq).trim();
            if (!key.startsWith("KEYCODE_")) continue;
            String rest = line.substring(eq + 1);
            int comma = rest.indexOf(',');
            String comp = (comma >= 0 ? rest.substring(0, comma) : rest).trim();
            if (comp.contains("/")) out.add(new String[]{key, normalizeComponent(comp)});
        }
        return out;
    }

    /**
     * コンポーネント名 "pkg/class" の class 部を完全名に正規化する。
     * - ".remotekey.GlobalKeyReceiver" のような相対表記 → pkg を前置
     * - "GlobalKeyReceiver" のような単純名 → pkg + "." を前置
     * - 完全名はそのまま
     */
    public static String normalizeComponent(String comp) {
        if (comp == null) return null;
        int slash = comp.indexOf('/');
        if (slash < 0) return comp;
        String pkg = comp.substring(0, slash).trim();
        String cls = comp.substring(slash + 1).trim();
        if (cls.startsWith(".")) {
            cls = pkg + cls;
        } else if (!cls.contains(".")) {
            cls = pkg + "." + cls;
        }
        return pkg + "/" + cls;
    }

    /**
     * 受信コンポーネントが属する「パッケージ全体」の無効化／有効化に使う
     * pm コマンドを組み立てる。
     *
     * コンポーネント単位の状態変更はシェル UID には一切許可されていない。
     * Android 7 以降、PackageManagerService はシェルからのコンポーネント
     * 状態変更を SecurityException
     * （"Shell cannot change component state for ..."）で拒否する。
     * `pm disable <pkg>/<class>`（DISABLED=2 へ）も
     * `pm disable-user --user 0 <pkg>/<class>`（DISABLED_USER=3 へ）も同様で、
     * v2.1 / v2.2 の実機テストで両方とも失敗が確認済み。回避フラグは存在しない。
     * シェルに許可されるのはパッケージ全体の状態遷移
     * {DEFAULT, ENABLED, DISABLED_USER} のみなので、切替はパッケージ単位で行う。
     *
     * 無効化: `pm disable-user --user 0 <pkg>`（パッケージを DISABLED_USER=3 へ）
     * 有効化: `pm enable --user 0 <pkg>`（パッケージを ENABLED へ戻す）
     */
    public static String toggleCommand(String pkg, boolean disable) {
        return disable
                ? "pm disable-user --user 0 " + pkg
                : "pm enable --user 0 " + pkg;
    }

    public static String packageOf(String component) {
        if (component == null) return "";
        int slash = component.indexOf('/');
        return slash >= 0 ? component.substring(0, slash) : component;
    }

    public static String classOf(String component) {
        if (component == null) return "";
        String norm = normalizeComponent(component);
        int slash = norm.indexOf('/');
        return slash >= 0 ? norm.substring(slash + 1) : norm;
    }

    /** パッケージの User 0 における有効状態の判定結果。 */
    public enum PackageState { DISABLED_USER, ENABLED_OR_DEFAULT, NOT_FOUND, UNKNOWN }

    public static final class PackageStateResult {
        public final PackageState status;
        /** User 0 の enabled 値（0=DEFAULT, 1=ENABLED, 3=DISABLED_USER）。読めなければ -1。 */
        public final int enabledValue;
        /** 判定の根拠となる dumpsys の抜粋（無い場合は空）。 */
        public final String excerpt;

        PackageStateResult(PackageState status, int enabledValue, String excerpt) {
            this.status = status;
            this.enabledValue = enabledValue;
            this.excerpt = excerpt == null ? "" : excerpt;
        }
    }

    private static final Pattern USER0_ENABLED =
            Pattern.compile("User 0:.*enabled=(\\d+)");

    /**
     * dumpsys package <pkg> の出力から、User 0 のパッケージ enabled 状態を判定する。
     * `User 0: ... enabled=<n>` 行の <n> を読む
     * （0=DEFAULT, 1=ENABLED, 2=DISABLED, 3=DISABLED_USER）。
     * - DISABLED_USER: enabled=3（pm disable-user で無効化された状態）
     * - ENABLED_OR_DEFAULT: enabled=0 または 1
     * - NOT_FOUND: 出力が空、または "Unable to find package" を含む
     *   （グローバルキー表が実在しないパッケージを指しているケース。
     *   X90J では com.sony.dtv.scrums.action がこれに当たった）
     * - UNKNOWN: 出力はあるが User 0 の enabled 行が見つからない、
     *   または想定外の値（パースできなかったケース）
     * 引数が null の場合は「実行自体できなかった」可能性と区別できないため
     * UNKNOWN のままにする（呼び出し側でも null は UNKNOWN として扱う）。
     */
    public static PackageStateResult verifyPackageState(String dumpsys) {
        if (dumpsys == null) {
            return new PackageStateResult(PackageState.UNKNOWN, -1, "");
        }
        if (dumpsys.trim().isEmpty()) {
            return new PackageStateResult(PackageState.NOT_FOUND, -1, "");
        }
        int ufp = dumpsys.indexOf("Unable to find package");
        if (ufp >= 0) {
            int end = dumpsys.indexOf('\n', ufp);
            String line = (end >= 0 ? dumpsys.substring(ufp, end)
                    : dumpsys.substring(ufp)).trim();
            return new PackageStateResult(PackageState.NOT_FOUND, -1, line);
        }
        for (String raw : dumpsys.split("\n")) {
            String line = raw.replace("\r", "");
            Matcher m = USER0_ENABLED.matcher(line);
            if (m.find()) {
                int value;
                try {
                    value = Integer.parseInt(m.group(1));
                } catch (NumberFormatException e) {
                    continue;
                }
                PackageState status;
                if (value == 3) {
                    status = PackageState.DISABLED_USER;
                } else if (value == 0 || value == 1) {
                    status = PackageState.ENABLED_OR_DEFAULT;
                } else {
                    status = PackageState.UNKNOWN;
                }
                return new PackageStateResult(status, value, line.trim());
            }
        }
        String head = dumpsys.length() > 600 ? dumpsys.substring(0, 600) : dumpsys;
        return new PackageStateResult(PackageState.UNKNOWN, -1, head.trim());
    }
}
