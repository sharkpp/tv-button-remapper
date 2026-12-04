package net.sharkpp.android.tvbuttonremapper;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import net.sharkpp.android.tvbuttonremapper.adb.AdbConnection;

import java.util.List;

/**
 * メイン画面:
 *  - ADB 接続状態（未接続時は tcpip 手順と鍵許可の案内）
 *  - グローバルキー受信コンポーネント一覧（dumpsys window policy を解析。
 *    切替はコンポーネント単位ではシェルから変更できないため、その受信先が
 *    属するパッケージ全体の無効化/有効化ボタン付き）
 *  - キーマッピング一覧（タップで編集へ）
 *  - ボタン追加
 */
public class MainActivity extends Activity {

    private LinearLayout root;
    private TextView connView;
    private LinearLayout globalKeyContainer;
    private List<String[]> globalKeys; // [keyName, component]
    private boolean fetchingKeys = false;

    private final AdbManager.StateListener stateListener = (state, detail) -> {
        updateConnView(state, detail);
        if (state == AdbManager.State.CONNECTED && globalKeys == null && !fetchingKeys) {
            fetchGlobalKeys();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String serviceError = null;
        try {
            RemapService.start(this);
        } catch (Exception e) {
            serviceError = e.getMessage();
        }
        buildUi();
        if (serviceError != null) {
            showResultDialog("サービス開始に失敗",
                    "常駐サービスの開始に失敗しました。\n\n" + serviceError);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        AdbManager.get(this).addStateListener(stateListener);
        buildUi();
        AdbManager mgr = AdbManager.get(this);
        updateConnView(mgr.state(), mgr.stateDetail());
        if (mgr.isConnected() && globalKeys == null && !fetchingKeys) {
            fetchGlobalKeys();
        }
    }

    @Override
    protected void onPause() {
        AdbManager.get(this).removeStateListener(stateListener);
        super.onPause();
    }

    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 32, 48, 32);
        root.setBackgroundColor(Color.rgb(18, 18, 22));

        TextView title = text("TV Button Remapper", 30, Color.WHITE);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        root.addView(text("■ ADB 接続状態", 20, Color.rgb(230, 170, 40)));
        connView = text("", 15, Color.LTGRAY);
        root.addView(connView);
        AdbManager mgr = AdbManager.get(this);
        updateConnView(mgr.state(), mgr.stateDetail());

        root.addView(text("■ グローバルキー受信コンポーネント（切替はパッケージ単位）",
                20, Color.rgb(230, 170, 40)));
        Button refresh = button("一覧を取得／更新");
        refresh.setOnClickListener(v -> fetchGlobalKeys());
        root.addView(refresh);
        globalKeyContainer = new LinearLayout(this);
        globalKeyContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(globalKeyContainer);
        renderGlobalKeys();

        root.addView(text("■ キーマッピング", 20, Color.rgb(230, 170, 40)));
        buildMappingSection();

        Button add = button("＋ ボタン追加（キーを押して学習）");
        add.setOnClickListener(v -> startActivity(new Intent(this, LearnActivity.class)));
        root.addView(add);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    private void updateConnView(AdbManager.State state, String detail) {
        if (connView == null) return;
        String s;
        switch (state) {
            case CONNECTED:
                s = "接続済み（" + detail + "）";
                connView.setTextColor(Color.rgb(120, 220, 120));
                break;
            case CONNECTING:
                s = "接続中… " + detail;
                connView.setTextColor(Color.rgb(230, 200, 90));
                break;
            default:
                s = "未接続 " + detail + "\n\n初回セットアップ:\n"
                        + "1. PC から `adb tcpip 5555` を実行して adbd を TCP モードにする\n"
                        + "2. このアプリが接続を試みたら、テレビ画面に出る\n"
                        + "   「USB デバッグを許可しますか？」ダイアログで許可する";
                connView.setTextColor(Color.rgb(230, 130, 130));
        }
        connView.setText(s);
    }

    // ---------- グローバルキー ----------

    private void fetchGlobalKeys() {
        AdbManager mgr = AdbManager.get(this);
        if (!mgr.isConnected()) {
            showResultDialog("一覧を取得できません",
                    "ADB 未接続のため `dumpsys window policy` を実行できませんでした。");
            return;
        }
        fetchingKeys = true;
        mgr.execAsync("dumpsys window policy", result -> {
            fetchingKeys = false;
            if (result == null) {
                showResultDialog("一覧の取得に失敗",
                        "`dumpsys window policy` の出力が取得できませんでした"
                                + "（未接続またはタイムアウト）。");
                return;
            }
            globalKeys = GlobalKeys.parse(result);
            renderGlobalKeys();
        });
    }

    private void renderGlobalKeys() {
        if (globalKeyContainer == null) return;
        globalKeyContainer.removeAllViews();
        if (globalKeys == null) {
            globalKeyContainer.addView(text(
                    "（未取得。「一覧を取得／更新」を押してください）", 15, Color.LTGRAY));
            return;
        }
        if (globalKeys.isEmpty()) {
            globalKeyContainer.addView(text(
                    "（GlobalKey の行が見つかりませんでした）", 15, Color.LTGRAY));
            return;
        }
        for (String[] e : globalKeys) {
            final String keyName = e[0];
            final String component = e[1];
            final String pkg = GlobalKeys.packageOf(component);
            globalKeyContainer.addView(text(keyName, 17, Color.WHITE));
            globalKeyContainer.addView(text(component, 13, Color.LTGRAY));
            globalKeyContainer.addView(text(
                    "切替対象はこの受信先が属するパッケージ全体です: " + pkg,
                    12, Color.rgb(230, 200, 90)));
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            Button disable = button("このパッケージ全体を無効化");
            disable.setOnClickListener(v -> runPackageToggle(pkg, true));
            Button enable = button("有効化（戻す）");
            enable.setOnClickListener(v -> runPackageToggle(pkg, false));
            row.addView(disable, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.addView(enable, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            globalKeyContainer.addView(row);
        }
        globalKeyContainer.addView(text(
                "※ コンポーネント単位の状態変更はシェル権限ではできないため、切替は "
                        + "パッケージ全体に対して行います。同じパッケージが複数の行に "
                        + "出ている場合（例: com.sony.dtv.sonyvendorservice は "
                        + "BUTTON_4/8/9 の3行）、どの行で操作しても対象は同一パッケージです。"
                        + "無効化すると、そのパッケージの他機能も含めて全体が止まります"
                        + "（元のキー動作＝アプリ起動や Play ストア表示も止まります）。"
                        + "「有効化（戻す）」でいつでも元に戻せます。"
                        + "切替を実行すると、実際のコマンド・出力・状態が変わったかの "
                        + "検証結果をダイアログで表示します。",
                12, Color.GRAY));
    }

    /**
     * パッケージ全体の無効化／有効化を実行し、実行後に dumpsys package で
     * User 0 の enabled 状態が実際に変わったかを検証して、
     * 結果をダイアログで表示する。
     * コンポーネント単位の変更はシェルから一切できない（Android 7 以降の
     * PackageManagerService の制限）ため、対象はパッケージ全体。
     */
    private void runPackageToggle(final String pkg, final boolean disable) {
        final String label = disable ? "無効化" : "有効化";
        final String command = GlobalKeys.toggleCommand(pkg, disable);
        AdbManager mgr = AdbManager.get(this);
        if (!mgr.isConnected()) {
            showResultDialog(label + "できませんでした",
                    "ADB 未接続のため実行できませんでした。\n\n対象パッケージ:\n" + pkg
                            + "\n\n実行予定コマンド:\n" + command);
            return;
        }
        mgr.execMarkedAsync(command, exec -> {
            if (exec == null) {
                showResultDialog(label + "に失敗しました",
                        "ADB 未接続のため実行できませんでした。\n\n対象パッケージ:\n" + pkg
                                + "\n\n実行コマンド:\n" + command);
                return;
            }
            mgr.execMarkedAsync("dumpsys package " + pkg, dump -> {
                StringBuilder msg = new StringBuilder();
                msg.append("対象パッケージ:\n").append(pkg).append("\n\n");
                msg.append("実行コマンド:\n").append(command).append("\n\n");
                msg.append("終了コード: ");
                if (exec.markerSeen) {
                    msg.append(exec.exitCode);
                } else if (exec.timedOut) {
                    msg.append("不明（タイムアウト。完了を確認できませんでした）");
                } else {
                    msg.append("不明（完了マーカー未受信。完了を確認できませんでした）");
                }
                msg.append("\n\n出力:\n");
                msg.append(exec.output.trim().isEmpty() ? "（出力なし）" : exec.output.trim());

                msg.append("\n\n検証（dumpsys package ").append(pkg)
                        .append(" の User 0 の enabled 状態）:\n");
                if (dump == null) {
                    msg.append("検証コマンドを実行できませんでした（未接続）。");
                } else {
                    GlobalKeys.PackageStateResult vr =
                            GlobalKeys.verifyPackageState(dump.output);
                    switch (vr.status) {
                        case DISABLED_USER:
                            msg.append(disable
                                    ? "無効化を確認しました（User 0: enabled=3 / DISABLED_USER）。"
                                    : "まだ無効化されたままです（User 0: enabled=3 / DISABLED_USER）。");
                            break;
                        case ENABLED_OR_DEFAULT:
                            msg.append(disable
                                    ? "状態が変わっていませんでした（User 0: enabled="
                                            + vr.enabledValue + "）。"
                                    : "有効化を確認しました（User 0: enabled="
                                            + vr.enabledValue + "）。");
                            break;
                        default:
                            msg.append("判定できませんでした");
                            if (vr.enabledValue >= 0) {
                                msg.append("（User 0: enabled=").append(vr.enabledValue)
                                        .append(" は想定外の値です）");
                            } else {
                                msg.append("（User 0 の enabled 値が読めませんでした）");
                            }
                            msg.append("。dumpsys の抜粋:\n")
                                    .append(vr.excerpt.isEmpty() ? "（抜粋なし）" : vr.excerpt);
                            break;
                    }
                    if (!dump.markerSeen) {
                        msg.append("\n（注: 検証コマンドの完了マーカーが未受信のため、"
                                + "出力が途中で切れている可能性があります）");
                    }
                }
                showResultDialog(label + "の結果", msg.toString());
            });
        });
    }

    /** 結果表示用ダイアログ。OK を押すまで残り、本文はスクロールできる。 */
    private void showResultDialog(String title, String message) {
        if (isFinishing()) return;
        TextView body = new TextView(this);
        body.setText(message);
        body.setTextSize(14);
        body.setTextColor(Color.LTGRAY);
        body.setPadding(44, 28, 44, 28);
        ScrollView sv = new ScrollView(this);
        sv.addView(body);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("OK", null)
                .create();
        dialog.show();
        android.widget.Button ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (ok != null) ok.requestFocus();
    }

    // ---------- マッピング ----------

    private void buildMappingSection() {
        List<Mapping> list = MappingStore.load(this);
        if (list.isEmpty()) {
            root.addView(text("（まだマッピングがありません。「ボタン追加」から学習してください）",
                    15, Color.LTGRAY));
            return;
        }
        PackageManager pm = getPackageManager();
        for (final Mapping m : list) {
            String appLabel = "";
            if (!m.pkg.isEmpty()) {
                try {
                    ApplicationInfo ai = pm.getApplicationInfo(m.pkg, 0);
                    appLabel = pm.getApplicationLabel(ai).toString();
                } catch (Exception e) {
                    appLabel = "(未インストール?)";
                }
            }
            String label = (m.name.isEmpty() ? "(名称未設定)" : m.name)
                    + "\nscan: " + m.scan
                    + "\n→ " + (m.pkg.isEmpty() ? "(未割当)" : appLabel + " / " + m.pkg);
            Button b = button(label);
            b.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
            b.setOnClickListener(v -> {
                Intent it = new Intent(this, EditActivity.class);
                it.putExtra("scan", m.scan);
                startActivity(it);
            });
            root.addView(b);
        }
    }

    // ---------- UI helpers ----------

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setPadding(0, 10, 0, 10);
        return t;
    }

    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(16);
        b.setAllCaps(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 6, 0, 6);
        b.setLayoutParams(lp);
        return b;
    }
}
