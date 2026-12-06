package net.sharkpp.android.tvbuttonremapper;

import android.content.Context;

/**
 * システムが出す「アプリが無効に設定されているため、使用できません」
 * トーストの抑制。
 *
 * トースト自体はシステム（pkg=android）が出しており、配送先
 * パッケージの状態（無効化／非表示／ユーザー削除）をどう変えても
 * 消えなかった。一方、Android 11 以降テキストトーストは SystemUI が
 * 描画するため、SystemUI の TOAST_WINDOW appops を deny にすると
 * 描画側で止まる（2026-12-07 実機で確認済み）。
 * 副作用: deny の間は他のアプリのトーストも表示されなくなる。
 */
public final class ToastSuppressor {

    private static final String COMMAND_PREFIX =
            "cmd appops set com.android.systemui TOAST_WINDOW ";

    private ToastSuppressor() {
    }

    /** 抑制の ON（deny）／OFF（allow）を即時適用する。未接続時は何もしない。 */
    public static void apply(Context ctx, boolean deny) {
        AdbManager mgr = AdbManager.get(ctx);
        if (!mgr.isConnected()) return;
        mgr.execMarkedAsync(COMMAND_PREFIX + (deny ? "deny" : "allow"), r -> {
        });
    }

    /** 設定されている抑制モードを現在の状態に反映する。 */
    public static void applyForMode(Context ctx) {
        apply(ctx, Settings.toastSuppressMode(ctx) == Settings.TOAST_MODE_ALWAYS);
    }
}
