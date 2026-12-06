package net.sharkpp.android.tvbuttonremapper;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * アプリ設定（SharedPreferences）。
 * - デバッグモード: 通常時は細かい表示（診断情報・コマンド出力・スキャンコード等）を
 *   出さず、デバッグモード ON のときだけ表示する。
 * - セットアップ完了フラグ: ADB 接続とグローバルキー受信コンポーネントの
 *   無効化が確認できたら立てる。完了していれば起動時はボタン追加画面を出す。
 */
public final class Settings {

    private static final String PREFS = "settings";
    private static final String KEY_DEBUG = "debug_mode";
    private static final String KEY_SETUP_DONE = "setup_completed";
    private static final String KEY_TOAST_MODE = "toast_suppress_mode";

    /** トースト抑制: しない（トーストは表示される）。 */
    public static final int TOAST_MODE_OFF = 0;
    /** トースト抑制: 常時（他のアプリのトーストも出なくなる）。 */
    public static final int TOAST_MODE_ALWAYS = 1;
    /** トースト抑制: サービスボタンを押したときだけ（数秒後に自動で戻す）。 */
    public static final int TOAST_MODE_ON_PRESS = 2;

    private Settings() {
    }

    public static boolean debugMode(Context ctx) {
        return prefs(ctx).getBoolean(KEY_DEBUG, false);
    }

    public static void setDebugMode(Context ctx, boolean value) {
        prefs(ctx).edit().putBoolean(KEY_DEBUG, value).apply();
    }

    public static int toastSuppressMode(Context ctx) {
        return prefs(ctx).getInt(KEY_TOAST_MODE, TOAST_MODE_OFF);
    }

    public static void setToastSuppressMode(Context ctx, int mode) {
        prefs(ctx).edit().putInt(KEY_TOAST_MODE, mode).apply();
    }

    public static boolean setupCompleted(Context ctx) {
        return prefs(ctx).getBoolean(KEY_SETUP_DONE, false);
    }

    public static void setSetupCompleted(Context ctx, boolean value) {
        prefs(ctx).edit().putBoolean(KEY_SETUP_DONE, value).apply();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
