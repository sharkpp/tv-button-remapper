package net.sharkpp.android.tvbuttonremapper;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * 編集画面: 名前の変更、割当先アプリの選択（AppPickerActivity）、削除、保存。
 * - アプリを選んだとき、名前欄が空欄なら選んだアプリの名前を自動で入れる。
 * - 割当先アプリはアイコンとアプリ名で表示する。
 * - スキャンコードなどの細かい表示はデバッグモードのときだけ。
 */
public class EditActivity extends Activity {

    private static final int REQ_PICK_APP = 1001;

    private String scan;
    private String selectedPkg = "";
    private EditText nameEdit;
    private TextView pkgView;
    private ImageView iconView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scan = getIntent().getStringExtra("scan");
        if (scan == null) scan = "";

        Mapping current = null;
        for (Mapping m : MappingStore.load(this)) {
            if (m.scan.equals(scan)) { current = m; break; }
        }
        if (current != null) selectedPkg = current.pkg;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 32, 48, 32);
        root.setBackgroundColor(UiKit.BG);

        root.addView(UiKit.header(this, "キーの編集"));
        if (Settings.debugMode(this)) {
            root.addView(UiKit.text(this, "スキャンコード: " + scan, 15, Color.LTGRAY));
        }

        root.addView(UiKit.text(this, "名前", 16, UiKit.ACCENT));
        nameEdit = new EditText(this);
        nameEdit.setSingleLine(true);
        nameEdit.setTextSize(18);
        nameEdit.setTextColor(Color.WHITE);
        nameEdit.setHint("例: Hulu");
        nameEdit.setHintTextColor(Color.GRAY);
        if (current != null) nameEdit.setText(current.name);
        root.addView(nameEdit);

        root.addView(UiKit.text(this, "割当先アプリ", 16, UiKit.ACCENT));
        LinearLayout appRow = new LinearLayout(this);
        appRow.setOrientation(LinearLayout.HORIZONTAL);
        appRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        iconView = new ImageView(this);
        int iconSize = (int) (56 * getResources().getDisplayMetrics().density);
        appRow.addView(iconView, new LinearLayout.LayoutParams(iconSize, iconSize));
        pkgView = UiKit.text(this, "", 16, Color.WHITE);
        appRow.addView(pkgView);
        root.addView(appRow);
        updatePkgView();

        Button pick = UiKit.button(this, "アプリを選ぶ");
        pick.setOnClickListener(v -> {
            Intent it = new Intent(this, AppPickerActivity.class);
            startActivityForResult(it, REQ_PICK_APP);
        });
        root.addView(pick);

        Button save = UiKit.button(this, "保存");
        save.setOnClickListener(v -> { save(); finish(); });
        root.addView(save);

        Button delete = UiKit.button(this, "このキーを削除");
        delete.setOnClickListener(v -> { delete(); finish(); });
        root.addView(delete);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    private void updatePkgView() {
        if (selectedPkg == null || selectedPkg.isEmpty()) {
            pkgView.setText("(未割当)");
            iconView.setImageDrawable(null);
            return;
        }
        String label = UiKit.appLabel(this, selectedPkg);
        if (Settings.debugMode(this)) {
            label += " / " + selectedPkg;
        }
        pkgView.setText(label);
        try {
            Drawable d = getPackageManager().getApplicationIcon(selectedPkg);
            iconView.setImageDrawable(d);
        } catch (Exception e) {
            iconView.setImageDrawable(null);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_APP && resultCode == RESULT_OK && data != null) {
            selectedPkg = data.getStringExtra("package");
            if (selectedPkg == null) selectedPkg = "";
            updatePkgView();
            // 名前欄が空欄のときは、選んだアプリの名前を自動で設定する
            if (nameEdit.getText().toString().trim().isEmpty()
                    && !selectedPkg.isEmpty()) {
                String label = data.getStringExtra("label");
                if (label == null || label.isEmpty()) {
                    label = UiKit.appLabel(this, selectedPkg);
                }
                nameEdit.setText(label);
            }
        }
    }

    private void save() {
        List<Mapping> list = MappingStore.load(this);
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
        MappingStore.save(this, list);
        Toast.makeText(this, "保存しました", Toast.LENGTH_SHORT).show();
    }

    private void delete() {
        List<Mapping> list = MappingStore.load(this);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).scan.equals(scan)) list.remove(i);
        }
        MappingStore.save(this, list);
        Toast.makeText(this, "削除しました", Toast.LENGTH_SHORT).show();
    }
}
