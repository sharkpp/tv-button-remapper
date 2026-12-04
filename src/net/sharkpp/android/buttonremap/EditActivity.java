package net.sharkpp.android.buttonremap;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * 編集画面: 名前の変更、割当先アプリの選択（AppPickerActivity）、削除、保存。
 */
public class EditActivity extends Activity {

    private static final int REQ_PICK_APP = 1001;

    private String scan;
    private String selectedPkg = "";
    private EditText nameEdit;
    private TextView pkgView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scan = getIntent().getStringExtra("scan");
        if (scan == null) scan = "";

        Mapping current = null;
        for (Mapping m : Bridge.loadMappings(this)) {
            if (m.scan.equals(scan)) { current = m; break; }
        }
        if (current != null) selectedPkg = current.pkg;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 32, 48, 32);
        root.setBackgroundColor(Color.rgb(18, 18, 22));

        root.addView(text("キーの編集", 26, Color.WHITE));
        root.addView(text("スキャンコード: " + scan, 15, Color.LTGRAY));

        root.addView(text("名前", 16, Color.rgb(230, 170, 40)));
        nameEdit = new EditText(this);
        nameEdit.setSingleLine(true);
        nameEdit.setTextSize(18);
        nameEdit.setTextColor(Color.WHITE);
        nameEdit.setHint("例: Hulu");
        nameEdit.setHintTextColor(Color.GRAY);
        if (current != null) nameEdit.setText(current.name);
        root.addView(nameEdit);

        root.addView(text("割当先アプリ", 16, Color.rgb(230, 170, 40)));
        pkgView = text("", 16, Color.WHITE);
        root.addView(pkgView);
        updatePkgView();

        Button pick = button("アプリを選ぶ");
        pick.setOnClickListener(v -> {
            Intent it = new Intent(this, AppPickerActivity.class);
            startActivityForResult(it, REQ_PICK_APP);
        });
        root.addView(pick);

        Button save = button("保存");
        save.setOnClickListener(v -> { save(); finish(); });
        root.addView(save);

        Button delete = button("このキーを削除");
        delete.setOnClickListener(v -> { delete(); finish(); });
        root.addView(delete);

        setContentView(root);
    }

    private void updatePkgView() {
        if (selectedPkg == null || selectedPkg.isEmpty()) {
            pkgView.setText("(未割当)");
            return;
        }
        String label = selectedPkg;
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(selectedPkg, 0);
            label = pm.getApplicationLabel(ai) + " / " + selectedPkg;
        } catch (Exception ignored) {
        }
        pkgView.setText(label);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_APP && resultCode == RESULT_OK && data != null) {
            selectedPkg = data.getStringExtra("package");
            if (selectedPkg == null) selectedPkg = "";
            updatePkgView();
        }
    }

    private void save() {
        List<Mapping> list = Bridge.loadMappings(this);
        boolean found = false;
        for (Mapping m : list) {
            if (m.scan.equals(scan)) {
                m.name = nameEdit.getText().toString().trim();
                m.pkg = selectedPkg;
                found = true;
                break;
            }
        }
        if (!found) {
            list.add(new Mapping(scan, nameEdit.getText().toString().trim(), selectedPkg));
        }
        Bridge.saveMappings(this, list);
        Toast.makeText(this, "保存しました", Toast.LENGTH_SHORT).show();
    }

    private void delete() {
        List<Mapping> list = Bridge.loadMappings(this);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).scan.equals(scan)) list.remove(i);
        }
        Bridge.saveMappings(this, list);
        Toast.makeText(this, "削除しました", Toast.LENGTH_SHORT).show();
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setPadding(0, 8, 0, 8);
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
