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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 割当先アプリ選択: 起動可能なインストール済みアプリを一覧表示する。
 * 先頭に「割り当て解除」。選択すると package エクストラを返して閉じる。
 */
public class AppPickerActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 32, 48, 32);
        root.setBackgroundColor(Color.rgb(18, 18, 22));

        TextView title = new TextView(this);
        title.setText("割当先アプリを選んでください");
        title.setTextSize(22);
        title.setTextColor(Color.WHITE);
        root.addView(title);
        TextView sub = new TextView(this);
        sub.setText(getPackageName());
        sub.setTextSize(13);
        sub.setTextColor(Color.GRAY);
        root.addView(sub);

        Button clear = rowButton("（割り当て解除）");
        clear.setOnClickListener(v -> pick("", ""));
        root.addView(clear);

        PackageManager pm = getPackageManager();
        List<ApplicationInfo> apps = pm.getInstalledApplications(0);
        List<String[]> rows = new ArrayList<>();
        for (ApplicationInfo ai : apps) {
            // 起動可能なアプリだけ（Leanback優先、なければ通常ランチャー）
            Intent li = pm.getLeanbackLaunchIntentForPackage(ai.packageName);
            if (li == null) li = pm.getLaunchIntentForPackage(ai.packageName);
            if (li == null) continue;
            if (ai.packageName.equals(getPackageName())) continue;
            String label;
            try {
                label = pm.getApplicationLabel(ai).toString();
            } catch (Exception e) {
                label = ai.packageName;
            }
            rows.add(new String[]{label, ai.packageName});
        }
        Collections.sort(rows, (a, b) -> a[0].compareToIgnoreCase(b[0]));

        if (rows.isEmpty()) {
            TextView t = new TextView(this);
            t.setText("（起動可能なアプリが見つかりません）");
            t.setTextColor(Color.LTGRAY);
            t.setTextSize(15);
            root.addView(t);
        }
        boolean debug = Settings.debugMode(this);
        for (String[] r : rows) {
            final String pkg = r[1];
            final String label = r[0];
            Button b = rowButton(debug ? label + "\n" + pkg : label);
            b.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
            UiKit.setButtonIcon(this, b, pkg, 72);
            b.setOnClickListener(v -> pick(pkg, label));
            root.addView(b);
        }

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    private void pick(String pkg, String label) {
        Intent data = new Intent();
        data.putExtra("package", pkg);
        data.putExtra("label", label);
        setResult(RESULT_OK, data);
        finish();
    }

    private Button rowButton(String s) {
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
