package net.sharkpp.android.tvbuttonremapper;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * `dumpsys window windows` の出力から前面アプリのパッケージ名を取り出す。
 * 起床時の推測上書き（SCREEN_ON 直後に元のサービスアプリが前面に
 * 来ていたら割り当て先を起動する）で使う。
 * Android 依存なし（JVM 単体テスト可能）。
 */
public final class ForegroundApp {

    // mCurrentFocus=Window{1a2b3c u0 com.example.app/com.example.app.MainActivity}
    private static final Pattern CURRENT_FOCUS = Pattern.compile(
            "mCurrentFocus=Window\\{[^}]*\\bu\\d+\\s+([A-Za-z0-9_.]+)/");
    // mFocusedApp=ActivityRecord{1a2b3c u0 com.example.app/.MainActivity t42}
    private static final Pattern FOCUSED_APP = Pattern.compile(
            "mFocusedApp=ActivityRecord\\{[^}]*\\bu\\d+\\s+([A-Za-z0-9_.]+)/");

    private ForegroundApp() {
    }

    /**
     * 前面アプリのパッケージ名。判定できなければ null。
     * mCurrentFocus を優先し、無ければ mFocusedApp を見る。
     */
    public static String parse(String dumpsysWindowOutput) {
        if (dumpsysWindowOutput == null || dumpsysWindowOutput.isEmpty()) {
            return null;
        }
        Matcher m = CURRENT_FOCUS.matcher(dumpsysWindowOutput);
        if (m.find()) return m.group(1);
        m = FOCUSED_APP.matcher(dumpsysWindowOutput);
        if (m.find()) return m.group(1);
        return null;
    }
}
