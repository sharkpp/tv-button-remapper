package net.sharkpp.android.tvbuttonremapper;

import android.app.Activity;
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
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * メイン画面:
 *  - ADB 接続状態（未接続時は tcpip 手順と鍵許可の案内）
 *  - グローバルキー受信コンポーネント一覧（dumpsys window policy を解析、
 *    無効化/有効化ボタン付き）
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
        try {
            RemapService.start(this);
        } catch (Exception e) {
            Toast.makeText(this, "サービス開始に失敗: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
        buildUi();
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

        root.addView(text("■ グローバルキー受信コンポーネント", 20, Color.rgb(230, 170, 40)));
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
            Toast.makeText(this, "ADB 未接続です", Toast.LENGTH_SHORT).show();
            return;
        }
        fetchingKeys = true;
        mgr.execAsync("dumpsys window policy", result -> {
            fetchingKeys = false;
            if (result == null) {
                Toast.makeText(this, "dumpsys の取得に失敗しました", Toast.LENGTH_LONG).show();
                return;
            }
            globalKeys = parseGlobalKeys(result);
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
            globalKeyContainer.addView(text(keyName, 17, Color.WHITE));
            globalKeyContainer.addView(text(component, 13, Color.LTGRAY));
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            Button disable = button("この受信先を無効化");
            disable.setOnClickListener(v -> runPm("pm disable " + component, "無効化"));
            Button enable = button("有効化（戻す）");
            enable.setOnClickListener(v -> runPm("pm enable " + component, "有効化"));
            row.addView(disable, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.addView(enable, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            globalKeyContainer.addView(row);
        }
        globalKeyContainer.addView(text(
                "※ 無効化すると、その受信先が担当する元のキー動作（アプリ起動や "
                        + "Play ストア表示）が止まります。現在有効かどうかは表示できません。",
                12, Color.GRAY));
    }

    private void runPm(String command, String label) {
        AdbManager.get(this).execAsync(command, result -> {
            if (result == null) {
                Toast.makeText(this, label + "に失敗（未接続またはタイムアウト）",
                        Toast.LENGTH_LONG).show();
            } else {
                String r = result.trim();
                Toast.makeText(this, label + "結果: " + (r.isEmpty() ? "(出力なし)" : r),
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    /** dumpsys window policy の行 "KEYCODE_X=pkg/class,dispatchWhenNonInteractive=false" を抽出。 */
    static List<String[]> parseGlobalKeys(String content) {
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
            if (comp.contains("/")) out.add(new String[]{key, comp});
        }
        return out;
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
