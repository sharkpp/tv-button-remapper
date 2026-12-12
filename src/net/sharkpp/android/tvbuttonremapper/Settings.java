package net.sharkpp.android.tvbuttonremapper;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * アプリ設定（SharedPreferences）。
 * - デバッグモード: 通常時は細かい表示（診断情報・コマンド出力・スキャンコード等）を
 *   出さず、デバッグモード ON のときだけ表示する。
 * - セットアップ完了フラグ: ADB 接続と動作モードの選択が確認できたら立てる。
 *   完了していれば起動時はボタン追加画面を出す。
 * - 動作モード: 上書きモード（推奨）と無効化方式（非推奨）のどちらで
 *   使うか。セットアップ画面のステップ2で選ぶ。
 */
public final class Settings {

    private static final String PREFS = "settings";
    private static final String KEY_DEBUG = "debug_mode";
    private static final String KEY_SETUP_DONE = "setup_completed";
    private static final String KEY_TOAST_MODE = "toast_suppress_mode";
    private static final String KEY_LAUNCH_DELAY = "launch_delay_ms";
    private static final String KEY_MODE = "operation_mode";
    private static final String KEY_WAKE_OVERRIDE = "wake_override_enabled";

    /** 動作モード: 未選択。 */
    public static final int MODE_UNSET = 0;
    /**
     * 動作モード: 上書きモード（推奨）。sonyvendorservice を有効のままにし、
     * 元のアプリが起動した後から割り当てアプリを前面に出して上書きする。
     */
    public static final int MODE_OVERRIDE = 1;
    /**
     * 動作モード: 無効化方式（非推奨）。受信先パッケージ全体を無効化して
     * 元のキー動作を止める。TV の基本機能に副作用が出ることがある。
     */
    public static final int MODE_DISABLE = 2;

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

    /**
     * 割り当てアプリの起動ディレイ（ms）。
     * sonyvendorservice を有効のまま使う「上書きモード」では、元の
     * アプリが先に起動するため、少し遅らせて割り当て側を後に前面へ
     * 出す。無効化して使う場合は 0（即時）でよい。
     */
    public static int launchDelayMs(Context ctx) {
        return prefs(ctx).getInt(KEY_LAUNCH_DELAY, 0);
    }

    public static void setLaunchDelayMs(Context ctx, int ms) {
        prefs(ctx).edit().putInt(KEY_LAUNCH_DELAY, ms).apply();
    }

    public static int toastSuppressMode(Context ctx) {
        return prefs(ctx).getInt(KEY_TOAST_MODE, TOAST_MODE_OFF);
    }

    public static void setToastSuppressMode(Context ctx, int mode) {
        prefs(ctx).edit().putInt(KEY_TOAST_MODE, mode).apply();
    }

    public static int operationMode(Context ctx) {
        return prefs(ctx).getInt(KEY_MODE, MODE_UNSET);
    }

    public static void setOperationMode(Context ctx, int mode) {
        prefs(ctx).edit().putInt(KEY_MODE, mode).apply();
    }

    /**
     * 起床時の推測上書き: 電源オフ中にサービスキーを押して起床した場合、
     * その押下自体は入力ストリームが開く前に起きるため検知できない。
     * SCREEN_ON 直後に元のサービスアプリが前面に来ていたら、割り当て先を
     * 起動して上書きする（既定 ON。誤爆が気になる場合は OFF にできる）。
     */
    public static boolean wakeOverrideEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_WAKE_OVERRIDE, true);
    }

    public static void setWakeOverrideEnabled(Context ctx, boolean value) {
        prefs(ctx).edit().putBoolean(KEY_WAKE_OVERRIDE, value).apply();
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
