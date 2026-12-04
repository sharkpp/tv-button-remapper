package net.sharkpp.android.tvbuttonremapper;

import java.util.ArrayList;
import java.util.List;

/**
 * グローバルキー表（dumpsys window policy）と、コンポーネントの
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
     * 受信コンポーネントの無効化／有効化に使う pm コマンドを組み立てる。
     *
     * 無効化は `pm disable` ではなく `pm disable-user --user 0` を使う。
     * この機種（XRJ-55X90J / Android 12）ではシェル UID がコンポーネント状態を
     * DISABLED（=2）に変更することが PackageManagerService で禁止されており、
     * `pm disable` は SecurityException
     * （"Shell cannot change component state for ... to 2"）で失敗する（実機確認済み）。
     * 許可されるのは DISABLED_USER（=3）に倒す `pm disable-user` で、
     * この状態でも対象は User 0 の disabledComponents に載るため、
     * {@link #verifyDisabled} でそのまま検証できる。
     *
     * 有効化（戻し）は `pm enable --user 0`。disable-user が付けた
     * ユーザー単位の DISABLED_USER を、同じくユーザー単位で ENABLED に戻す
     * 対のコマンドで、実行後は disabledComponents から外れる。
     */
    public static String toggleCommand(String component, boolean disable) {
        return disable
                ? "pm disable-user --user 0 " + component
                : "pm enable --user 0 " + component;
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

    public enum Verify { DISABLED, NOT_DISABLED, UNKNOWN }

    public static final class VerifyResult {
        public final Verify status;
        /** 判定の根拠となる dumpsys の抜粋（無い場合は空）。 */
        public final String excerpt;

        VerifyResult(Verify status, String excerpt) {
            this.status = status;
            this.excerpt = excerpt == null ? "" : excerpt;
        }
    }

    /**
     * dumpsys package <pkg> の出力について、User 0 の disabledComponents に
     * 対象コンポーネントが含まれるかを判定する。
     * - DISABLED: disabledComponents に対象があった
     * - NOT_DISABLED: User 0 セクションは読めたが対象は無かった
     * - UNKNOWN: User 0 セクション自体が見つからず判定できない
     */
    public static VerifyResult verifyDisabled(String dumpsys, String component) {
        if (dumpsys == null || dumpsys.isEmpty()) {
            return new VerifyResult(Verify.UNKNOWN, "");
        }
        String cls = classOf(component);
        String[] lines = dumpsys.split("\n");
        boolean inUser0 = false;
        boolean sawUser0 = false;
        boolean inDisabled = false;
        StringBuilder excerpt = new StringBuilder();
        for (String raw : lines) {
            String line = raw.replace("\r", "");
            String trimmed = line.trim();
            if (trimmed.startsWith("User ")) {
                inUser0 = trimmed.startsWith("User 0:");
                if (inUser0) sawUser0 = true;
                inDisabled = false;
                continue;
            }
            if (!inUser0) continue;
            if (trimmed.startsWith("disabledComponents:")) {
                inDisabled = true;
                excerpt.append(line).append('\n');
                continue;
            }
            if (inDisabled) {
                if (trimmed.isEmpty() || trimmed.endsWith(":")) {
                    inDisabled = false;
                    continue;
                }
                excerpt.append(line).append('\n');
                if (trimmed.equals(cls) || trimmed.equals(component)
                        || trimmed.endsWith("/" + cls)) {
                    return new VerifyResult(Verify.DISABLED, excerpt.toString().trim());
                }
            }
        }
        if (!sawUser0) {
            String head = dumpsys.length() > 600 ? dumpsys.substring(0, 600) : dumpsys;
            return new VerifyResult(Verify.UNKNOWN, head.trim());
        }
        return new VerifyResult(Verify.NOT_DISABLED, excerpt.toString().trim());
    }
}
