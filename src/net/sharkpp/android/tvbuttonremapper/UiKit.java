package net.sharkpp.android.tvbuttonremapper;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 画面共通 UI: ヘッダー（アプリ名＋アプリ ID＋ハンバーガーメニュー）、
 * テキスト／ボタンの生成、結果ダイアログ。
 * アプリ ID（applicationId）はデバッグモードに関係なく常に表示する。
 * 細かい情報（診断・コマンド・出力など）はデバッグモードのときだけ出す。
 */
public final class UiKit {

    public static final int BG = Color.rgb(18, 18, 22);
    public static final int ACCENT = Color.rgb(230, 170, 40);
    public static final int GREEN = Color.rgb(120, 220, 120);
    public static final int RED = Color.rgb(230, 130, 130);
    public static final int YELLOW = Color.rgb(230, 200, 90);

    /** メニューからインポート／エクスポートを選べる画面が実装する。 */
    public interface MenuHost {
        void onExportRequested();

        void onImportRequested();
    }

    private UiKit() {
    }

    // ---------- ヘッダーとメニュー ----------

    /**
     * ヘッダー行を作る。左にアプリ名・画面名・アプリ ID、
     * 右にハンバーガーメニューボタンを置く。
     */
    public static LinearLayout header(final Activity act, String screenTitle) {
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, 0, 0, 16);

        LinearLayout left = new LinearLayout(act);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(act);
        title.setText("TV Button Remapper");
        title.setTextSize(24);
        title.setTextColor(Color.WHITE);
        left.addView(title);
        TextView sub = new TextView(act);
        sub.setText(screenTitle + "　|　" + act.getPackageName());
        sub.setTextSize(13);
        sub.setTextColor(Color.GRAY);
        left.addView(sub);
        bar.addView(left, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        Button menu = new Button(act);
        menu.setText("≡ メニュー");
        menu.setTextSize(16);
        menu.setAllCaps(false);
        styleButton(act, menu);
        menu.setOnClickListener(v -> showMenu(act));
        bar.addView(menu);
        return bar;
    }

    /** ハンバーガーメニューをダイアログで開く。 */
    public static void showMenu(final Activity act) {
        final java.util.List<String> labels = new java.util.ArrayList<>();
        final java.util.List<Runnable> actions = new java.util.ArrayList<>();

        labels.add("ボタン追加画面（ホーム）");
        actions.add(() -> {
            Intent it = new Intent(act, MainActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            act.startActivity(it);
        });
        labels.add("ボタンを追加");
        actions.add(() -> act.startActivity(new Intent(act, LearnActivity.class)));
        labels.add("セットアップ（ADB接続・受信コンポーネント無効化）");
        actions.add(() -> act.startActivity(new Intent(act, SetupActivity.class)));
        if (act instanceof MenuHost) {
            labels.add("設定をエクスポート");
            actions.add(() -> ((MenuHost) act).onExportRequested());
            labels.add("設定をインポート");
            actions.add(() -> ((MenuHost) act).onImportRequested());
        }
        final boolean debug = Settings.debugMode(act);
        labels.add("デバッグモード: " + (debug ? "ON" : "OFF") + "（切り替える）");
        actions.add(() -> {
            Settings.setDebugMode(act, !debug);
            act.recreate();
        });
        labels.add("バージョン情報");
        actions.add(() -> act.startActivity(new Intent(act, AboutActivity.class)));
        labels.add("使用コンポーネントのライセンス");
        actions.add(() -> act.startActivity(new Intent(act, LicensesActivity.class)));

        new AlertDialog.Builder(act)
                .setTitle("メニュー")
                .setItems(labels.toArray(new CharSequence[0]),
                        (d, which) -> actions.get(which).run())
                .show();
    }

    // ---------- 結果ダイアログ ----------

    /**
     * 結果表示用ダイアログ（OK を押すまで残り、本文はスクロールできる）。
     * 通常時は shortMessage だけ、デバッグモードでは detail（コマンドや
     * 出力などの詳細）も表示する。
     */
    public static void showResult(Activity act, String title, String shortMessage,
                                  String detail, Runnable onDismiss) {
        if (act.isFinishing()) return;
        String message = shortMessage;
        if (Settings.debugMode(act) && detail != null && !detail.isEmpty()) {
            message = shortMessage + "\n\n［詳細］\n" + detail;
        }
        TextView body = new TextView(act);
        body.setText(message);
        body.setTextSize(14);
        body.setTextColor(Color.LTGRAY);
        body.setPadding(44, 28, 44, 28);
        ScrollView sv = new ScrollView(act);
        sv.addView(body);
        AlertDialog dialog = new AlertDialog.Builder(act)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("OK", null)
                .create();
        if (onDismiss != null) {
            dialog.setOnDismissListener(d -> onDismiss.run());
        }
        dialog.show();
        Button ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (ok != null) ok.requestFocus();
    }

    public static void showResult(Activity act, String title, String shortMessage,
                                  String detail) {
        showResult(act, title, shortMessage, detail, null);
    }

    // ---------- 部品 ----------

    public static TextView text(Context ctx, String s, int sp, int color) {
        TextView t = new TextView(ctx);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setPadding(0, 10, 0, 10);
        return t;
    }

    public static Button button(Context ctx, String s) {
        Button b = new Button(ctx);
        b.setText(s);
        b.setTextSize(16);
        b.setAllCaps(false);
        styleButton(ctx, b);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 6, 0, 6);
        b.setLayoutParams(lp);
        return b;
    }

    /**
     * ボタンの見た目を統一し、フォーカス状態をはっきり分かるようにする。
     * 通常時: 濃いグレー地に白文字。フォーカス時／押下時: アクセント色の
     * 地に黒文字＋白い枠線（テレビの標準ボタンはフォーカスが見にくいため）。
     */
    public static void styleButton(Context ctx, Button b) {
        float d = ctx.getResources().getDisplayMetrics().density;
        android.graphics.drawable.StateListDrawable sld =
                new android.graphics.drawable.StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused},
                roundedRect(ACCENT, Color.WHITE, d));
        sld.addState(new int[]{android.R.attr.state_pressed},
                roundedRect(ACCENT, Color.WHITE, d));
        sld.addState(new int[]{},
                roundedRect(Color.rgb(52, 52, 60), Color.rgb(130, 130, 140), d));
        b.setBackground(sld);
        b.setTextColor(new android.content.res.ColorStateList(
                new int[][]{
                        {android.R.attr.state_focused},
                        {android.R.attr.state_pressed},
                        {}},
                new int[]{Color.BLACK, Color.BLACK, Color.WHITE}));
        b.setFocusable(true);
        b.setPadding((int) (16 * d), (int) (10 * d), (int) (16 * d), (int) (10 * d));
    }

    private static android.graphics.drawable.GradientDrawable roundedRect(
            int fill, int stroke, float density) {
        android.graphics.drawable.GradientDrawable g =
                new android.graphics.drawable.GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(10 * density);
        g.setStroke((int) (2 * density), stroke);
        return g;
    }

    /** 割当先アプリの表示名を返す（未インストール等は pkg 名や注記）。 */
    public static String appLabel(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return "(未割当)";
        try {
            PackageManager pm = ctx.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return "(未インストール?) " + pkg;
        }
    }

    /** ボタンの左側にアプリアイコンを表示する（取得できなければ何もしない）。 */
    public static void setButtonIcon(Context ctx, Button b, String pkg, int sizePx) {
        if (pkg == null || pkg.isEmpty()) return;
        try {
            Drawable d = ctx.getPackageManager().getApplicationIcon(pkg);
            d = d.mutate();
            d.setBounds(0, 0, sizePx, sizePx);
            b.setCompoundDrawables(d, null, null, null);
            b.setCompoundDrawablePadding(16);
        } catch (Exception ignored) {
        }
    }
}
