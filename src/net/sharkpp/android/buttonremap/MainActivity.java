package net.sharkpp.android.buttonremap;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * メイン画面:
 *  (a) グローバルキー受信コンポーネント一覧（globalkeys.txt 由来、無効化/有効化ボタン付き）
 *  (b) キーマッピング一覧（mappings.json 由来、タップで編集へ）
 *  (c) ボタン追加ボタン
 */
public class MainActivity extends Activity {

    private LinearLayout root;
    private TextView statusView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        buildUi(); // 戻ってきたら最新状態で再描画
    }

    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 32, 48, 32);
        root.setBackgroundColor(Color.rgb(18, 18, 22));

        TextView title = text("ボタンリマップ", 30, Color.WHITE);
        title.setGravity(Gravity.CENTER);
        root.addView(title);
        root.addView(text("共有フォルダ: " + Bridge.dir(this).getAbsolutePath(), 13, Color.GRAY));

        // (a) グローバルキー受信コンポーネント
        root.addView(text("■ グローバルキー受信コンポーネント", 20, Color.rgb(230, 170, 40)));
        buildGlobalKeySection();

        // (b) キーマッピング
        root.addView(text("■ キーマッピング", 20, Color.rgb(230, 170, 40)));
        buildMappingSection();

        // (c) ボタン追加
        Button add = button("＋ ボタン追加（キーを押して学習）");
        add.setOnClickListener(v -> startActivity(new Intent(this, LearnActivity.class)));
        root.addView(add);

        // デーモンの実行結果（status.log の末尾）
        root.addView(text("■ デーモンの状態 (status.log)", 20, Color.rgb(230, 170, 40)));
        statusView = text("", 13, Color.LTGRAY);
        root.addView(statusView);
        String st = Bridge.readText(Bridge.file(this, "status.log"));
        if (st == null || st.trim().isEmpty()) {
            statusView.setText("（status.log がありません。デーモンが起動していない可能性があります）");
        } else {
            String[] lines = st.split("\n");
            StringBuilder tail = new StringBuilder();
            for (int i = Math.max(0, lines.length - 12); i < lines.length; i++) {
                tail.append(lines[i]).append("\n");
            }
            statusView.setText(tail.toString());
        }

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    private void buildGlobalKeySection() {
        File f = Bridge.file(this, "globalkeys.txt");
        String content = Bridge.readText(f);
        List<String[]> entries = parseGlobalKeys(content);
        if (entries.isEmpty()) {
            root.addView(text("globalkeys.txt がまだありません。\n"
                    + "先にデーモン（buttonremap_daemon.sh）を起動してください。\n"
                    + "手順は README を参照。", 15, Color.LTGRAY));
            return;
        }
        for (String[] e : entries) {
            final String keyName = e[0];
            final String component = e[1];
            root.addView(text(keyName, 17, Color.WHITE));
            root.addView(text(component, 13, Color.LTGRAY));
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            Button disable = button("この受信先を無効化");
            disable.setOnClickListener(v -> {
                Bridge.queueCommand(this, "pm disable " + component);
                toastQueued("無効化コマンドをキューに入れました: " + component);
            });
            Button enable = button("有効化（戻す）");
            enable.setOnClickListener(v -> {
                Bridge.queueCommand(this, "pm enable " + component);
                toastQueued("有効化コマンドをキューに入れました: " + component);
            });
            row.addView(disable, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.addView(enable, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            root.addView(row);
        }
        root.addView(text("※ 無効化/有効化はデーモンが commands.txt 経由で実行します。"
                + "結果は下の status.log に出ます。現在有効かどうかはこの画面では分かりません。",
                12, Color.GRAY));
    }

    /** dumpsys の行 "KEYCODE_X=pkg/class,dispatchWhenNonInteractive=false" を [key, component] に分解。 */
    private List<String[]> parseGlobalKeys(String content) {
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

    private void buildMappingSection() {
        List<Mapping> list = Bridge.loadMappings(this);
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

    private void toastQueued(String msg) {
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show();
        // status 表示を更新するため少し待って再描画
        root.postDelayed(this::buildUi, 2500);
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
