package net.sharkpp.android.tvbuttonremapper;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * ボタン追加画面（ホーム）:
 *  - ヘッダー（アプリ名・画面名・ハンバーガーメニュー）
 *  - ADB 接続状態（1行のみ。診断などの細かい表示はデバッグモード時のみ）
 *  - 「ボタン追加」を先頭に置き、その下にキーマッピング一覧
 *    （割当先アプリのアイコンと名前を表示、タップで編集へ）
 * セットアップが完了していれば起動時はこの画面が出る。未完了なら
 * 初回起動時にセットアップ画面へ誘導する（メニューからも開ける）。
 * 設定のインポート／エクスポートはメニューから。この TV にはファイル
 * 選択画面（SAF）を扱えるアプリが無いため、Download フォルダ
 * （ADB 経由でコピー／読み取り）とアプリ専用フォルダを使う。
 */
public class MainActivity extends Activity implements UiKit.MenuHost {

    private static final String EXPORT_FILE_NAME = "tv-button-remapper-settings.json";
    private static final String DOWNLOAD_PATH = "/sdcard/Download/" + EXPORT_FILE_NAME;

    /** このプロセスでセットアップ画面への自動誘導を済ませたか。 */
    private static boolean routedToSetup = false;

    private TextView connView;
    private TextView diagView;

    private final AdbManager.StateListener stateListener = (state, detail) ->
            updateConnView(state);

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
            UiKit.showResult(this, "サービス開始に失敗",
                    "常駐サービスの開始に失敗しました。", String.valueOf(serviceError));
        }
        if (!Settings.setupCompleted(this) && !routedToSetup) {
            routedToSetup = true;
            startActivity(new Intent(this, SetupActivity.class));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        AdbManager.get(this).addStateListener(stateListener);
        buildUi();
        updateConnView(AdbManager.get(this).state());
    }

    @Override
    protected void onPause() {
        AdbManager.get(this).removeStateListener(stateListener);
        super.onPause();
    }

    private void buildUi() {
        boolean debug = Settings.debugMode(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 32, 48, 32);
        root.setBackgroundColor(UiKit.BG);

        root.addView(UiKit.header(this, "ボタン追加"));

        connView = UiKit.text(this, "", 15, Color.LTGRAY);
        root.addView(connView);
        if (debug) {
            diagView = UiKit.text(this, "", 13, Color.GRAY);
            root.addView(diagView);
        } else {
            diagView = null;
        }
        updateConnView(AdbManager.get(this).state());

        if (!Settings.setupCompleted(this)) {
            root.addView(UiKit.text(this,
                    "セットアップが完了していません。", 15, UiKit.YELLOW));
            Button setup = UiKit.button(this, "セットアップを開く");
            setup.setOnClickListener(v ->
                    startActivity(new Intent(this, SetupActivity.class)));
            root.addView(setup);
        }

        // ボタン追加は先頭に置く
        Button add = UiKit.button(this, "＋ ボタン追加（キーを押して学習）");
        add.setTextSize(18);
        add.setOnClickListener(v -> startActivity(new Intent(this, LearnActivity.class)));
        root.addView(add);

        root.addView(UiKit.text(this, "■ キーマッピング", 20, UiKit.ACCENT));
        buildMappingSection(root, debug);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    private void updateConnView(AdbManager.State state) {
        if (diagView != null) {
            AdbManager mgr = AdbManager.get(this);
            diagView.setText("［診断］" + mgr.inputDiagnosticsText()
                    + "\n［接続統計］" + mgr.debugStatsText()
                    + "\n［イベント履歴］\n" + EventLog.text(this));
        }
        if (connView == null) return;
        switch (state) {
            case CONNECTED:
                connView.setText("ADB接続済み・キー監視中");
                connView.setTextColor(UiKit.GREEN);
                break;
            case CONNECTING:
                connView.setText("ADB接続中…");
                connView.setTextColor(UiKit.YELLOW);
                break;
            default:
                connView.setText("ADB未接続（メニューのセットアップで確認できます）");
                connView.setTextColor(UiKit.RED);
        }
    }

    // ---------- マッピング一覧 ----------

    private void buildMappingSection(LinearLayout root, boolean debug) {
        List<Mapping> list = MappingStore.load(this);
        if (list.isEmpty()) {
            root.addView(UiKit.text(this,
                    "（まだマッピングがありません。「ボタン追加」から学習してください）",
                    15, Color.LTGRAY));
            return;
        }
        for (final Mapping m : list) {
            String name = m.name.isEmpty() ? "(名称未設定)" : m.name;
            String label = name + "\n→ " + UiKit.appLabel(this, m.pkg);
            if (debug) {
                label += "\nscan: " + m.scan
                        + (m.pkg.isEmpty() ? "" : " / " + m.pkg);
            }
            Button b = UiKit.button(this, label);
            b.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
            UiKit.setButtonIcon(this, b, m.pkg, 72);
            b.setOnClickListener(v -> {
                Intent it = new Intent(this, EditActivity.class);
                it.putExtra("scan", m.scan);
                startActivity(it);
            });
            root.addView(b);
        }
    }

    // ---------- インポート／エクスポート ----------
    // この TV にはファイル選択画面（SAF）を扱えるアプリが無く、SAF の
    // インテントを出すと「これを実行できるアプリケーションがありません」
    // というシステムトーストだけが出て何も起きない。そのため SAF は
    // 使わず、Download フォルダ（ADB 経由）とアプリ専用フォルダを使う。

    @Override
    public void onExportRequested() {
        File dir = getExternalFilesDir(null);
        if (dir == null) {
            UiKit.showResult(this, "エクスポートに失敗",
                    "保存先フォルダを取得できませんでした。", "");
            return;
        }
        final File f = new File(dir, EXPORT_FILE_NAME);
        try {
            FileOutputStream out = new FileOutputStream(f, false);
            out.write(MappingStore.toJson(MappingStore.load(this))
                    .getBytes(StandardCharsets.UTF_8));
            out.close();
        } catch (Exception e) {
            UiKit.showResult(this, "エクスポートに失敗",
                    "書き出しに失敗しました。", String.valueOf(e));
            return;
        }
        AdbManager mgr = AdbManager.get(this);
        if (!mgr.isConnected()) {
            UiKit.showResult(this, "エクスポートしました",
                    "設定を書き出しました。\n保存先: " + f.getAbsolutePath()
                            + "\n（ADB 接続中は Download フォルダにも"
                            + "コピーします）",
                    "");
            return;
        }
        mgr.execMarkedAsync("cp " + f.getAbsolutePath() + " " + DOWNLOAD_PATH
                + " && ls -l " + DOWNLOAD_PATH, r -> {
            boolean ok = r != null && r.markerSeen && r.exitCode == 0;
            UiKit.showResult(this, "エクスポートしました",
                    ok
                            ? "設定を書き出しました。\n保存先: " + DOWNLOAD_PATH
                            : "設定をアプリ専用フォルダに書き出しました。\n"
                                    + "保存先: " + f.getAbsolutePath()
                                    + "\n（Download フォルダへのコピーは"
                                    + "できませんでした）",
                    "アプリ専用フォルダの控え: " + f.getAbsolutePath());
        });
    }

    @Override
    public void onImportRequested() {
        AdbManager mgr = AdbManager.get(this);
        if (mgr.isConnected()) {
            // まず Download フォルダのファイルをシェル経由で読む
            mgr.execMarkedAsync("cat " + DOWNLOAD_PATH, r -> {
                if (r != null && r.markerSeen && r.exitCode == 0
                        && !r.output.trim().isEmpty()) {
                    confirmImport(r.output);
                } else {
                    importFromLocalFile();
                }
            });
        } else {
            importFromLocalFile();
        }
    }

    /** アプリ専用フォルダのファイルを読む（Download に無い場合）。 */
    private void importFromLocalFile() {
        File dir = getExternalFilesDir(null);
        File f = dir == null ? null : new File(dir, EXPORT_FILE_NAME);
        if (f == null || !f.exists()) {
            UiKit.showResult(this, "インポートできません",
                    "インポートできるファイルが見つかりませんでした。\n"
                            + DOWNLOAD_PATH + "\nまたは\n"
                            + (f == null ? "" : f.getAbsolutePath())
                            + "\nにファイルを置いてから、もう一度"
                            + "インポートしてください。",
                    "");
            return;
        }
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            InputStream in = new java.io.FileInputStream(f);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            confirmImport(new String(bos.toByteArray(), StandardCharsets.UTF_8));
        } catch (Exception e) {
            UiKit.showResult(this, "インポートに失敗",
                    "ファイルの読み込みに失敗しました。", String.valueOf(e));
        }
    }

    /** インポート内容を確認してから現在の設定と置き換える。 */
    private void confirmImport(String json) {
        final List<Mapping> imported = MappingStore.parseJson(json);
        if (imported.isEmpty()) {
            UiKit.showResult(this, "インポートできません",
                    "ファイルからマッピングを読み取れませんでした。",
                    "読み取れた件数: 0");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("インポートの確認")
                .setMessage(imported.size() + " 件のマッピングを読み込みました。\n"
                        + "現在の設定は置き換えられます。よろしいですか？")
                .setPositiveButton("置き換える", (d, w) -> {
                    MappingStore.save(this, imported);
                    buildUi();
                    updateConnView(AdbManager.get(this).state());
                    UiKit.showResult(this, "インポートしました",
                            imported.size() + " 件のマッピングを取り込みました。", "");
                })
                .setNegativeButton("キャンセル", null)
                .show();
    }
}
