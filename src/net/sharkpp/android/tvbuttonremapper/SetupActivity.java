package net.sharkpp.android.tvbuttonremapper;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import net.sharkpp.android.tvbuttonremapper.adb.AdbConnection;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * セットアップ画面: 2項目を縦に並べ、完了した項目にはチェックマークを付ける。
 *  1. ADB 接続
 *  2. 動作モードの選択
 *     - 上書きモード（推奨）: sonyvendorservice を有効のままにし、元の
 *       アプリが起動した後から割り当てアプリを前面に出して上書きする。
 *       選んだ時点でステップ2は OK（起動ディレイが 0 なら 900ms にする）。
 *     - 無効化方式（非推奨）: 受信先パッケージ全体を無効化して元の
 *       キー動作を止める。対象パッケージのいずれかが無効化された
 *       状態（DISABLED_USER / HIDDEN / ユーザー削除）になれば OK。
 *       モード未選択でも、既に何か無効化されていれば OK とする
 *       （無効化方式で使っていた既存ユーザー向け）。
 * NG の場合はこの画面で順番に試せる（接続は自動リトライされ、無効化は
 * 一覧のトグルボタンから実行できる）。両方 OK になるとセットアップ完了
 * フラグを立て、次回起動からはボタン追加画面が直接開く。
 * 設定後もメニューからいつでもこの画面を開ける。
 *
 * 受信コンポーネントの切替はコンポーネント単位ではシェルから変更できない
 * ため、その受信先が属するパッケージ全体を対象にする。無効化はトースト
 * 対策として pm hide 方式を第1手段とし、効かなければ従来の
 * pm disable-user 方式にフォールバックする（GlobalKeys 参照）。
 */
public class SetupActivity extends Activity {

    private TextView step1View;
    private TextView step1Detail;
    private TextView step2View;
    private TextView modeView;
    private LinearLayout globalKeyContainer;
    private LinearLayout doneContainer;

    private List<String[]> globalKeys; // [keyName, component]
    private boolean fetchingKeys = false;
    private final Map<String, GlobalKeys.PackageState> packageStates = new HashMap<>();
    private final Set<String> statePending = new LinkedHashSet<>();

    private final AdbManager.StateListener stateListener = (state, detail) -> {
        updateStep1(state);
        if (state == AdbManager.State.CONNECTED && globalKeys == null && !fetchingKeys) {
            fetchGlobalKeys();
        }
        evaluateCompletion();
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            RemapService.start(this);
        } catch (Exception ignored) {
        }
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingHuntResult != null) {
            String[] r = pendingHuntResult;
            pendingHuntResult = null;
            UiKit.showResult(this, r[0], r[1], r[2]);
        }
        AdbManager.get(this).addStateListener(stateListener);
        AdbManager mgr = AdbManager.get(this);
        updateStep1(mgr.state());
        updatePowerView();
        if (mgr.isConnected() && globalKeys == null && !fetchingKeys) {
            fetchGlobalKeys();
        }
        evaluateCompletion();
    }

    @Override
    protected void onPause() {
        AdbManager.get(this).removeStateListener(stateListener);
        super.onPause();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 32, 48, 32);
        root.setBackgroundColor(UiKit.BG);

        root.addView(UiKit.header(this, "セットアップ"));

        // ---- ステップ1: ADB 接続 ----
        step1View = UiKit.text(this, "", 20, Color.WHITE);
        root.addView(step1View);
        step1Detail = UiKit.text(this, "", 14, Color.LTGRAY);
        root.addView(step1Detail);
        Button devBtn = UiKit.button(this, "開発者向けオプションを開く");
        devBtn.setOnClickListener(v -> openDevelopmentSettings());
        root.addView(devBtn);

        // ---- ステップ2: 動作モードの選択 ----
        step2View = UiKit.text(this, "", 20, Color.WHITE);
        root.addView(step2View);
        root.addView(UiKit.text(this,
                "サービスボタンを押したときの元の動作をどう扱うかを"
                        + "選びます。\n"
                        + "・上書きモード（推奨）: 元のアプリの起動はそのままにし、"
                        + "少し遅らせて割り当てたアプリを前面に出して上書きします。"
                        + "TV の基本機能に影響しません（元のアプリが一瞬見える"
                        + "ことがあります）。\n"
                        + "・無効化方式（非推奨）: 受信先パッケージ全体を無効化して"
                        + "元の動作を止めます。sonyvendorservice はリモコンや"
                        + "チューナーなど TV の基本機能の一部も担っているため、"
                        + "無効化するとリモコンが効かなくなったりテレビ画面が"
                        + "真っ黒になることが実機で確認されています。",
                14, Color.LTGRAY));
        modeView = UiKit.text(this, "", 15, Color.LTGRAY);
        root.addView(modeView);
        Button overrideBtn = UiKit.button(this, "上書きモードにする（推奨）");
        overrideBtn.setOnClickListener(v -> setOperationMode(Settings.MODE_OVERRIDE));
        root.addView(overrideBtn);
        Button disableModeBtn = UiKit.button(this, "無効化方式にする（非推奨）");
        disableModeBtn.setOnClickListener(v -> setOperationMode(Settings.MODE_DISABLE));
        root.addView(disableModeBtn);
        updateModeView();
        root.addView(UiKit.text(this,
                "グローバルキー受信先の一覧（無効化方式で使う場合や、"
                        + "無効化を戻す場合に使います）",
                15, Color.WHITE));
        Button refresh = UiKit.button(this, "一覧を取得／更新");
        refresh.setOnClickListener(v -> fetchGlobalKeys());
        root.addView(refresh);
        globalKeyContainer = new LinearLayout(this);
        globalKeyContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(globalKeyContainer);
        renderGlobalKeys();

        // ---- 完了表示 ----
        doneContainer = new LinearLayout(this);
        doneContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(doneContainer);

        // ---- 推奨設定（任意）: 省電力の対象外 ----
        root.addView(UiKit.text(this, "■ 推奨設定（任意）", 18, UiKit.ACCENT));
        root.addView(UiKit.text(this,
                "テレビの省電力機能でこのアプリが終了させられると、"
                        + "サービスキーが効かなくなります。省電力の対象外に"
                        + "しておくと安定します。",
                14, Color.LTGRAY));
        powerView = UiKit.text(this, "", 15, Color.LTGRAY);
        root.addView(powerView);
        Button powerBtn = UiKit.button(this, "省電力の対象外にする");
        powerBtn.setOnClickListener(v -> openPowerSettings());
        root.addView(powerBtn);
        updatePowerView();

        // ---- トースト抑制 ----
        root.addView(UiKit.text(this, "トースト抑制", 18, Color.WHITE));
        root.addView(UiKit.text(this,
                "サービスボタンを押したときに出る「アプリが無効に設定"
                        + "されているため、使用できません」はシステムが出す"
                        + "トーストで、パッケージの状態では消せなかった。"
                        + "描画側（SystemUI）のトースト表示を止めることで"
                        + "抑制できる（実機確認済み）。",
                14, Color.LTGRAY));
        toastModeView = UiKit.text(this, "", 15, Color.LTGRAY);
        root.addView(toastModeView);
        Button toastOffBtn = UiKit.button(this, "抑制しない");
        toastOffBtn.setOnClickListener(v -> setToastMode(Settings.TOAST_MODE_OFF));
        root.addView(toastOffBtn);
        Button toastAlwaysBtn = UiKit.button(this, "常時抑制する");
        toastAlwaysBtn.setOnClickListener(v -> setToastMode(Settings.TOAST_MODE_ALWAYS));
        root.addView(toastAlwaysBtn);
        Button toastPressBtn = UiKit.button(this, "ボタンを押したときだけ抑制する");
        toastPressBtn.setOnClickListener(v -> setToastMode(Settings.TOAST_MODE_ON_PRESS));
        root.addView(toastPressBtn);
        updateToastModeView();

        // ---- 割り当てアプリの起動タイミング ----
        root.addView(UiKit.text(this, "割り当てアプリの起動タイミング", 18, Color.WHITE));
        root.addView(UiKit.text(this,
                "sonyvendorservice を有効のまま使う「上書きモード」では、"
                        + "ボタンを押すと元のアプリが先に起動します。起動を"
                        + "少し遅らせると、割り当てたアプリが後から前面に"
                        + "出て上書きできます（元のアプリが一瞬見えることが"
                        + "あります）。sonyvendorservice を無効化して使う"
                        + "場合は「すぐに起動」で問題ありません。",
                14, Color.LTGRAY));
        launchDelayView = UiKit.text(this, "", 15, Color.LTGRAY);
        root.addView(launchDelayView);
        Button delay0Btn = UiKit.button(this, "すぐに起動（0ms）");
        delay0Btn.setOnClickListener(v -> setLaunchDelay(0));
        root.addView(delay0Btn);
        Button delay900Btn = UiKit.button(this, "900ms 遅らせて起動（上書きモード用）");
        delay900Btn.setOnClickListener(v -> setLaunchDelay(900));
        root.addView(delay900Btn);
        updateLaunchDelayView();

        // ---- 起床時の推測上書き ----
        root.addView(UiKit.text(this, "起床時の推測上書き", 18, Color.WHITE));
        root.addView(UiKit.text(this,
                "電源オフ中にサービスキーを押してテレビを起こした場合、"
                        + "その押下は検知できないため、元のアプリだけが"
                        + "起動してしまいます。これを ON にすると、起床直後に"
                        + "元のサービスアプリが前面に来ていた場合に、"
                        + "割り当てたアプリを起動して上書きします。"
                        + "寝る前に開いていた元のアプリが前面に残っていた"
                        + "場合などに誤って発火することがあります。",
                14, Color.LTGRAY));
        wakeOverrideView = UiKit.text(this, "", 15, Color.LTGRAY);
        root.addView(wakeOverrideView);
        Button wakeOnBtn = UiKit.button(this, "推測上書きを ON にする");
        wakeOnBtn.setOnClickListener(v -> setWakeOverride(true));
        root.addView(wakeOnBtn);
        Button wakeOffBtn = UiKit.button(this, "推測上書きを OFF にする");
        wakeOffBtn.setOnClickListener(v -> setWakeOverride(false));
        root.addView(wakeOffBtn);
        updateWakeOverrideView();

        // ---- デバッグ: トーストの発生元調査 ----
        if (Settings.debugMode(this)) {
            Button huntBtn = UiKit.button(this,
                    "【デバッグ】トーストの発生元を調べる");
            huntBtn.setOnClickListener(v -> startToastHunt());
            root.addView(huntBtn);
        }

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);

        updateStep1(AdbManager.get(this).state());
        updateStep2View();
    }

    /** 動作モードの表示を更新する。 */
    private void updateModeView() {
        if (modeView == null) return;
        String label;
        switch (Settings.operationMode(this)) {
            case Settings.MODE_OVERRIDE:
                label = "現在の設定: 上書きモード";
                break;
            case Settings.MODE_DISABLE:
                label = "現在の設定: 無効化方式";
                break;
            default:
                label = "現在の設定: 未選択";
                break;
        }
        modeView.setText(label);
    }

    /** 動作モードを変更する。 */
    private void setOperationMode(int mode) {
        Settings.setOperationMode(this, mode);
        updateModeView();
        if (mode == Settings.MODE_OVERRIDE) {
            boolean delaySet = false;
            if (Settings.launchDelayMs(this) == 0) {
                Settings.setLaunchDelayMs(this, 900);
                updateLaunchDelayView();
                delaySet = true;
            }
            UiKit.showResult(this, "設定しました",
                    "上書きモードにしました。sonyvendorservice は有効の"
                            + "ままにしてください（無効化している場合は下の"
                            + "一覧から「有効化する（戻す）」で戻してください）。"
                            + (delaySet
                                    ? "\n割り当てアプリの起動ディレイを 900ms に"
                                            + "設定しました。"
                                    : ""),
                    "");
        } else {
            UiKit.showResult(this, "設定しました",
                    "無効化方式にしました。下の一覧から対象パッケージ"
                            + "（通常は com.sony.dtv.sonyvendorservice）を"
                            + "無効化してください。TV の基本機能に副作用が"
                            + "出ることがあります。問題が出たら「有効化する"
                            + "（戻す）」で戻し、上書きモードを使ってください。",
                    "");
        }
        evaluateCompletion();
    }

    /** 起動タイミングの表示を更新する。 */
    private void updateLaunchDelayView() {
        if (launchDelayView == null) return;
        launchDelayView.setText("現在の設定: 起動ディレイ "
                + Settings.launchDelayMs(this) + "ms");
    }

    /** 起動ディレイを変更する。 */
    private void setLaunchDelay(int ms) {
        Settings.setLaunchDelayMs(this, ms);
        updateLaunchDelayView();
        UiKit.showResult(this, "設定しました",
                ms > 0
                        ? "割り当てアプリを " + ms + "ms 遅らせて起動します。"
                                + "sonyvendorservice が有効な「上書きモード」"
                                + "向けの設定です。"
                        : "割り当てアプリをすぐに起動します。", "");
    }

    /** 起床時の推測上書きの表示を更新する。 */
    private void updateWakeOverrideView() {
        if (wakeOverrideView == null) return;
        wakeOverrideView.setText("現在の設定: "
                + (Settings.wakeOverrideEnabled(this) ? "ON" : "OFF"));
    }

    /** 起床時の推測上書きを変更する。 */
    private void setWakeOverride(boolean enabled) {
        Settings.setWakeOverrideEnabled(this, enabled);
        updateWakeOverrideView();
        UiKit.showResult(this, "設定しました",
                enabled
                        ? "起床時の推測上書きを ON にしました。電源オフ中に"
                                + "サービスキーを押して起こした場合も、割り当てた"
                                + "アプリが後から起動します。"
                        : "起床時の推測上書きを OFF にしました。",
                "");
    }

    /** トースト抑制モードの表示を更新する。 */
    private void updateToastModeView() {
        if (toastModeView == null) return;
        String label;
        switch (Settings.toastSuppressMode(this)) {
            case Settings.TOAST_MODE_ALWAYS:
                label = "現在の設定: 常時抑制";
                break;
            case Settings.TOAST_MODE_ON_PRESS:
                label = "現在の設定: ボタンを押したときだけ抑制";
                break;
            default:
                label = "現在の設定: 抑制しない";
                break;
        }
        toastModeView.setText(label);
    }

    /** トースト抑制モードを変更し、即時に反映する。 */
    private void setToastMode(int mode) {
        Settings.setToastSuppressMode(this, mode);
        ToastSuppressor.applyForMode(this);
        updateToastModeView();
        String msg;
        switch (mode) {
            case Settings.TOAST_MODE_ALWAYS:
                msg = "常時抑制にしました。この間、他のアプリのトーストも"
                        + "表示されなくなります。";
                break;
            case Settings.TOAST_MODE_ON_PRESS:
                msg = "ボタンを押したときだけ抑制するようにしました。"
                        + "押下の検知と同時に抑制をかけるため、タイミングに"
                        + "よっては一瞬表示されることがあります。その場合は"
                        + "「常時抑制」を使ってください。";
                break;
            default:
                msg = "抑制をやめました。トーストは表示されるように"
                        + "なります。";
                break;
        }
        UiKit.showResult(this, "設定しました", msg,
                AdbManager.get(this).isConnected()
                        ? ""
                        : "※ ADB 未接続のため、抑制の切り替えは次回接続時に"
                                + "反映されます。");
    }

    /** 開発者向けオプション画面を開く（PC を使わず TV 上で設定するため）。 */
    private void openDevelopmentSettings() {
        android.content.Intent dev = new android.content.Intent(
                android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
        if (dev.resolveActivity(getPackageManager()) != null) {
            startActivity(dev);
            return;
        }
        android.content.Intent settings = new android.content.Intent(
                android.provider.Settings.ACTION_SETTINGS);
        if (settings.resolveActivity(getPackageManager()) != null) {
            startActivity(settings);
            return;
        }
        UiKit.showResult(this, "設定画面を開けませんでした",
                "システム設定画面を開けませんでした。テレビの設定から"
                        + "「開発者向けオプション」を開いてください。", "");
    }

    // ---------- トースト発生元調査（デバッグ） ----------

    private android.app.AlertDialog huntProgress;
    private String[] pendingHuntResult;

    private void startToastHunt() {
        if (!AdbManager.get(this).isConnected()) {
            UiKit.showResult(this, "調べられません",
                    "ADB 未接続のため調査できません。", "");
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("トーストの発生元調査")
                .setMessage("OK を押すと15秒間調査します。その間にサービス"
                        + "ボタンを押して、トーストを表示させてください。")
                .setPositiveButton("OK", (d, w) -> runToastHunt())
                .setNegativeButton("キャンセル", null)
                .show();
    }

    /** execMarkedAsync を同期的に待つ（調査スレッド用）。失敗時は null。 */
    private AdbConnection.ExecResult execSync(String command, long timeoutMs) {
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(1);
        final AdbConnection.ExecResult[] box = new AdbConnection.ExecResult[1];
        AdbManager.get(this).execMarkedAsync(command, r -> {
            box[0] = r;
            latch.countDown();
        });
        try {
            latch.await(timeoutMs + 10000, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        return box[0];
    }

    private void runToastHunt() {
        huntProgress = new android.app.AlertDialog.Builder(this)
                .setTitle("調査中…")
                .setMessage("サービスボタンを押して、トーストを表示させてください。")
                .setCancelable(false)
                .show();
        new Thread(() -> {
            java.util.LinkedHashSet<Integer> uids = new java.util.LinkedHashSet<>();
            execSync("logcat -c", 5000);
            long end = System.currentTimeMillis() + 15000;
            while (System.currentTimeMillis() < end) {
                AdbConnection.ExecResult r = execSync("dumpsys window windows", 8000);
                if (r != null) {
                    uids.addAll(ToastHunt.findToastOwnerUids(r.output));
                }
                try {
                    Thread.sleep(250);
                } catch (InterruptedException e) {
                    break;
                }
            }
            AdbConnection.ExecResult pkgs = execSync("pm list packages -U", 10000);
            AdbConnection.ExecResult logs =
                    execSync("logcat -d | grep -i toast | tail -30", 10000);

            StringBuilder detail = new StringBuilder();
            detail.append("sonyvendorservice の現在の状態: ")
                    .append(huntStateLabel(
                            packageStates.get("com.sony.dtv.sonyvendorservice")))
                    .append("\n");
            String shortMsg;
            if (uids.isEmpty()) {
                shortMsg = "トーストを捕捉できませんでした。もう一度試してください。";
            } else {
                for (int uid : uids) {
                    String names = pkgs == null ? ""
                            : ToastHunt.packagesForUid(pkgs.output, uid);
                    detail.append("トースト所有者: uid ").append(uid);
                    if (!names.isEmpty()) detail.append(" = ").append(names);
                    detail.append("\n");
                }
                shortMsg = uids.contains(1000)
                        ? "トーストはシステム（uid 1000）が出しています。"
                        : "トーストの発生元が分かりました（詳細を見てください）。";
            }
            detail.append("\nlogcat の toast 関連行:\n")
                    .append(logs == null || logs.output.trim().isEmpty()
                            ? "（なし）" : logs.output.trim());
            final String sm = shortMsg;
            final String dt = detail.toString();
            runOnUiThread(() -> {
                if (huntProgress != null) {
                    huntProgress.dismiss();
                    huntProgress = null;
                }
                try {
                    UiKit.showResult(this, "トースト発生元 調査結果", sm, dt);
                } catch (Exception e) {
                    // 割当先アプリが前面に出ていてダイアログを出せない場合は、
                    // この画面に戻ったときに表示する
                    pendingHuntResult = new String[]{"トースト発生元 調査結果", sm, dt};
                }
            });
        }, "toast-hunt").start();
    }

    private String huntStateLabel(GlobalKeys.PackageState st) {
        if (st == null) return "未取得";
        switch (st) {
            case ENABLED_OR_DEFAULT:
                return "有効";
            case DISABLED_USER:
                return "無効（ユーザー無効化）";
            case HIDDEN:
                return "無効（非表示）";
            case NOT_INSTALLED_USER:
                return "無効（ユーザーから削除）";
            case NOT_FOUND:
                return "パッケージが見つかりません";
            default:
                return "不明";
        }
    }

    private TextView powerView;
    private TextView toastModeView;
    private TextView launchDelayView;
    private TextView wakeOverrideView;

    private boolean isIgnoringBattery() {
        android.os.PowerManager pm = (android.os.PowerManager)
                getSystemService(POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    /** 省電力の対象外かどうかを表示する。 */
    private void updatePowerView() {
        if (powerView == null) return;
        boolean ignoring = isIgnoringBattery();
        powerView.setText(ignoring
                ? "現在の状態: 省電力の対象外です ✓"
                : "現在の状態: 省電力の対象になっている可能性があります");
        powerView.setTextColor(ignoring ? UiKit.GREEN : UiKit.YELLOW);
    }

    /**
     * 省電力の対象外にする。この TV では対象外リクエスト画面やアプリ情報
     * 画面を開くインテントが効かない（設定画面が開かない）ため、ADB 接続中
     * はシェルから deviceidle のホワイトリストへ直接登録する。
     * 未接続時のみ従来の設定画面方式を試す。
     */
    private void openPowerSettings() {
        AdbManager mgr = AdbManager.get(this);
        if (mgr.isConnected()) {
            final String command =
                    "dumpsys deviceidle whitelist +" + getPackageName();
            mgr.execMarkedAsync(command, r -> {
                updatePowerView();
                boolean ok = isIgnoringBattery();
                StringBuilder detail = new StringBuilder();
                detail.append("実行コマンド:\n").append(command).append("\n\n");
                if (r != null) {
                    detail.append("終了コード: ")
                            .append(r.markerSeen ? r.exitCode : "（未確認）")
                            .append("\n出力: ")
                            .append(r.output.trim().isEmpty()
                                    ? "（なし）" : r.output.trim());
                }
                UiKit.showResult(this,
                        ok ? "設定しました" : "実行しました",
                        ok
                                ? "省電力の対象外に設定しました。"
                                : "コマンドを実行しました。反映に少し時間が"
                                        + "かかることがあります。この画面に"
                                        + "戻ったときに状態表示を確認してください。",
                        detail.toString());
            });
            return;
        }
        android.content.Intent req = new android.content.Intent(
                android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
        req.setData(android.net.Uri.parse("package:" + getPackageName()));
        if (req.resolveActivity(getPackageManager()) != null) {
            startActivity(req);
            return;
        }
        UiKit.showResult(this, "設定画面を開けませんでした",
                "ADB 未接続のため直接設定できず、システム設定画面も"
                        + "開けませんでした。ADB 接続後に、もう一度この"
                        + "ボタンを押してください。", "");
    }

    // ---------- ステップ表示と完了判定 ----------

    private void updateStep1(AdbManager.State state) {
        if (step1View == null) return;
        boolean connected = state == AdbManager.State.CONNECTED;
        step1View.setText((connected ? "✓" : "✗") + " 1. ADB接続");
        step1View.setTextColor(connected ? UiKit.GREEN : UiKit.RED);
        if (step1Detail != null) {
            String s;
            if (connected) {
                s = "接続済みです。";
            } else if (state == AdbManager.State.CONNECTING) {
                s = "接続中です…";
            } else {
                s = "未接続です。接続は自動で繰り返し試行されます。\n\n"
                        + "初回セットアップ（PC は不要です）:\n"
                        + "1. 下のボタンから開発者向けオプションを開き、"
                        + "「ADBデバッグ」を ON にする\n"
                        + "   （この TV では ON にすると adbd が接続を"
                        + "受け付けるようになります）\n"
                        + "2. このアプリが接続を試みたら、テレビ画面に出る\n"
                        + "   「USB デバッグを許可しますか？」ダイアログで"
                        + "「常に許可する」にチェックして許可する";
            }
            if (Settings.debugMode(this)) {
                s += "\n\n［接続統計］" + AdbManager.get(this).debugStatsText()
                        + "\n［イベント履歴］\n" + EventLog.text(this);
            }
            step1Detail.setText(s);
        }
    }

    /**
     * ステップ2の OK 判定。
     * 上書きモードを選んでいれば OK。無効化方式（または未選択）の場合は、
     * 実在する受信先パッケージのどれかが無効化されていれば OK。
     */
    private boolean step2Ok() {
        if (Settings.operationMode(this) == Settings.MODE_OVERRIDE) return true;
        if (globalKeys == null) return false;
        for (String[] e : globalKeys) {
            GlobalKeys.PackageState st = packageStates.get(GlobalKeys.packageOf(e[1]));
            if (st != null && GlobalKeys.isDisabledLike(st)) return true;
        }
        return false;
    }

    /** ステップ2の状態がまだ取得途中かどうか。 */
    private boolean step2Pending() {
        if (globalKeys == null) return true;
        if (!statePending.isEmpty()) return true;
        for (String[] e : globalKeys) {
            if (!packageStates.containsKey(GlobalKeys.packageOf(e[1]))) return true;
        }
        return false;
    }

    private void updateStep2View() {
        if (step2View == null) return;
        int mode = Settings.operationMode(this);
        if (mode == Settings.MODE_OVERRIDE) {
            step2View.setText("✓ 2. 動作モードの選択（上書きモード）");
            step2View.setTextColor(UiKit.GREEN);
        } else if (step2Ok()) {
            step2View.setText("✓ 2. 動作モードの選択（無効化方式）");
            step2View.setTextColor(UiKit.GREEN);
        } else if (mode == Settings.MODE_UNSET) {
            step2View.setText("✗ 2. 動作モードの選択"
                    + "（下のボタンで選んでください）");
            step2View.setTextColor(UiKit.RED);
        } else if (!AdbManager.get(this).isConnected()) {
            step2View.setText("✗ 2. 動作モードの選択（無効化方式："
                    + "ADB接続後に無効化できます）");
            step2View.setTextColor(UiKit.RED);
        } else if (step2Pending()) {
            step2View.setText("… 2. 動作モードの選択（無効化方式：確認中）");
            step2View.setTextColor(UiKit.YELLOW);
        } else {
            step2View.setText("✗ 2. 動作モードの選択（無効化方式："
                    + "下の一覧から対象パッケージを無効化してください）");
            step2View.setTextColor(UiKit.RED);
        }
    }

    private void evaluateCompletion() {
        updateStep2View();
        boolean done = AdbManager.get(this).isConnected() && step2Ok();
        if (done) {
            Settings.setSetupCompleted(this, true);
        }
        if (doneContainer == null) return;
        doneContainer.removeAllViews();
        if (done) {
            doneContainer.addView(UiKit.text(this,
                    "✓ セットアップ完了。次回からはボタン追加画面が直接開きます。",
                    17, UiKit.GREEN));
            Button toHome = UiKit.button(this, "ボタン追加画面へ");
            toHome.setOnClickListener(v -> finish());
            doneContainer.addView(toHome);
        }
    }

    // ---------- グローバルキー一覧 ----------

    private void fetchGlobalKeys() {
        AdbManager mgr = AdbManager.get(this);
        if (!mgr.isConnected()) {
            UiKit.showResult(this, "一覧を取得できません",
                    "ADB 未接続のため一覧を取得できませんでした。",
                    "`dumpsys window policy` を実行できませんでした。");
            return;
        }
        fetchingKeys = true;
        mgr.execAsync("dumpsys window policy", result -> {
            fetchingKeys = false;
            if (result == null) {
                UiKit.showResult(this, "一覧の取得に失敗",
                        "一覧を取得できませんでした。",
                        "`dumpsys window policy` の出力が取得できませんでした"
                                + "（未接続またはタイムアウト）。");
                return;
            }
            globalKeys = GlobalKeys.parse(result);
            renderGlobalKeys();
            fetchAllPackageStates();
            evaluateCompletion();
        });
    }

    private void fetchAllPackageStates() {
        if (globalKeys == null) return;
        Set<String> pkgs = new LinkedHashSet<>();
        for (String[] e : globalKeys) pkgs.add(GlobalKeys.packageOf(e[1]));
        for (String pkg : pkgs) fetchPackageState(pkg);
    }

    private void fetchPackageState(final String pkg) {
        AdbManager mgr = AdbManager.get(this);
        if (!mgr.isConnected()) return;
        if (!statePending.add(pkg)) return;
        mgr.execMarkedAsync("dumpsys package " + pkg, dump -> {
            GlobalKeys.PackageState st = dump == null
                    ? GlobalKeys.PackageState.UNKNOWN
                    : GlobalKeys.verifyPackageState(dump.output).status;
            if (st == GlobalKeys.PackageState.NOT_FOUND) {
                // hidden なパッケージは dumpsys package で見つからない
                // ことがある。その場合は `pm list packages -u` で実在を
                // 確認し、見えるなら HIDDEN とみなす（戻す手段を失わない
                // ため、NOT_FOUND のままにはしない）。
                mgr.execMarkedAsync("pm list packages -u " + pkg, list -> {
                    statePending.remove(pkg);
                    GlobalKeys.PackageState st2 = list != null
                            && GlobalKeys.listOutputContainsPackage(list.output, pkg)
                            ? GlobalKeys.PackageState.HIDDEN
                            : GlobalKeys.PackageState.NOT_FOUND;
                    packageStates.put(pkg, st2);
                    renderGlobalKeys();
                    evaluateCompletion();
                });
                return;
            }
            statePending.remove(pkg);
            packageStates.put(pkg, st);
            renderGlobalKeys();
            evaluateCompletion();
        });
    }

    private void renderGlobalKeys() {
        if (globalKeyContainer == null) return;
        boolean debug = Settings.debugMode(this);
        globalKeyContainer.removeAllViews();
        if (globalKeys == null) {
            globalKeyContainer.addView(UiKit.text(this,
                    "（未取得。「一覧を取得／更新」を押してください）", 15, Color.LTGRAY));
            return;
        }
        if (globalKeys.isEmpty()) {
            globalKeyContainer.addView(UiKit.text(this,
                    "（GlobalKey の行が見つかりませんでした）", 15, Color.LTGRAY));
            return;
        }
        for (String[] e : globalKeys) {
            final String keyName = e[0];
            final String component = e[1];
            final String pkg = GlobalKeys.packageOf(component);
            globalKeyContainer.addView(UiKit.text(this,
                    keyName + " → " + pkg, 16, Color.WHITE));
            if (debug) {
                globalKeyContainer.addView(UiKit.text(this, component, 13, Color.LTGRAY));
                globalKeyContainer.addView(UiKit.text(this,
                        "切替対象はこの受信先が属するパッケージ全体です: " + pkg,
                        12, UiKit.YELLOW));
            }

            GlobalKeys.PackageState st = packageStates.get(pkg);
            boolean pending = statePending.contains(pkg);
            if (st == null && pending) {
                globalKeyContainer.addView(UiKit.text(this,
                        "現在の状態: 取得中…", 14, Color.GRAY));
            } else if (st == GlobalKeys.PackageState.ENABLED_OR_DEFAULT) {
                globalKeyContainer.addView(UiKit.text(this,
                        "現在の状態: 有効", 14, UiKit.GREEN));
                Button toggle = UiKit.button(this, "このパッケージ全体を無効化する");
                toggle.setOnClickListener(v -> runPackageToggle(pkg, true));
                globalKeyContainer.addView(toggle);
            } else if (st == GlobalKeys.PackageState.DISABLED_USER) {
                globalKeyContainer.addView(UiKit.text(this,
                        "現在の状態: 無効（ユーザー無効化）", 14, UiKit.RED));
                Button toggle = UiKit.button(this, "このパッケージ全体を有効化する（戻す）");
                toggle.setOnClickListener(v -> runPackageToggle(pkg, false));
                globalKeyContainer.addView(toggle);
                // 旧方式（disable-user）で無効化されている場合は、トースト
                // 対策の「無い」状態にする方式へ切り替えるボタンを出す。
                Button toHide = UiKit.button(this,
                        "hide／削除方式に切り替える（トースト対策）");
                toHide.setOnClickListener(v -> runPackageToggle(pkg, true));
                globalKeyContainer.addView(toHide);
            } else if (st == GlobalKeys.PackageState.HIDDEN) {
                globalKeyContainer.addView(UiKit.text(this,
                        "現在の状態: 無効（非表示）", 14, UiKit.RED));
                Button toggle = UiKit.button(this, "このパッケージ全体を有効化する（戻す）");
                toggle.setOnClickListener(v -> runPackageToggle(pkg, false));
                globalKeyContainer.addView(toggle);
            } else if (st == GlobalKeys.PackageState.NOT_INSTALLED_USER) {
                globalKeyContainer.addView(UiKit.text(this,
                        "現在の状態: 無効（ユーザーから削除）", 14, UiKit.RED));
                Button toggle = UiKit.button(this, "このパッケージ全体を有効化する（戻す）");
                toggle.setOnClickListener(v -> runPackageToggle(pkg, false));
                globalKeyContainer.addView(toggle);
            } else if (st == GlobalKeys.PackageState.NOT_FOUND) {
                globalKeyContainer.addView(UiKit.text(this,
                        "現在の状態: パッケージが見つかりません"
                                + "（この受信先は実在しないパッケージを指しています）",
                        14, UiKit.RED));
                Button none = UiKit.button(this, "切替できません");
                none.setEnabled(false);
                globalKeyContainer.addView(none);
            } else {
                // 状態不明: 片方の操作だけ出すと「戻す」手段が消えるため両方出す。
                globalKeyContainer.addView(UiKit.text(this,
                        "現在の状態: 不明（取得できませんでした）", 14, UiKit.YELLOW));
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                Button disable = UiKit.button(this, "このパッケージ全体を無効化");
                disable.setOnClickListener(v -> runPackageToggle(pkg, true));
                Button enable = UiKit.button(this, "有効化（戻す）");
                enable.setOnClickListener(v -> runPackageToggle(pkg, false));
                row.addView(disable, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                row.addView(enable, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                globalKeyContainer.addView(row);
            }
        }
        globalKeyContainer.addView(UiKit.text(this,
                debug
                        ? "※ コンポーネント単位の状態変更はシェル権限ではできないため、"
                                + "切替はパッケージ全体に対して行います。同じパッケージが"
                                + "複数の行に出ている場合（例: com.sony.dtv.sonyvendorservice は "
                                + "BUTTON_4/8/9 の3行）、どの行で操作しても対象は同一"
                                + "パッケージで、状態表示も連動して更新されます。"
                                + "無効化はトースト対策として「無い」状態にする方式"
                                + "（pm hide → pm uninstall --user 0）を順に試し、"
                                + "どちらでも状態が変わらなければ pm disable-user "
                                + "方式にフォールバックします。無効化すると、そのパッケージの"
                                + "他機能も含めて全体が止まります（元のキー動作＝アプリ起動や "
                                + "Play ストア表示も止まります）。「有効化する（戻す）」で"
                                + "いつでも元に戻せます。切替直後に再起動すると設定の"
                                + "保存が間に合わず元に戻ることがあるため、すぐの再起動は"
                                + "避けてください。"
                                + "\n【推奨】sonyvendorservice はリモコンや"
                                + "チューナーなど TV の基本機能の一部も担って"
                                + "います。無効化すると、リモコンが効かなく"
                                + "なったりテレビ画面が真っ黒になることが"
                                + "実機で確認されました。基本的には有効のまま、"
                                + "「割り当てアプリの起動タイミング」を遅らせる"
                                + "上書きモードでの利用を推奨します。"
                        : "※ 切替はパッケージ全体に対して行います。無効化すると元の"
                                + "キー動作も止まります。「有効化する（戻す）」で元に戻せます。"
                                + "\n【推奨】sonyvendorservice はリモコンや"
                                + "チューナーなど TV の基本機能の一部も担って"
                                + "います。無効化すると不具合が出ることがある"
                                + "ため、有効のまま使う上書きモードを推奨します。",
                12, Color.GRAY));
    }

    // ---------- 切替の実行 ----------

    /**
     * パッケージ全体の無効化／有効化を実行し、dumpsys package で実際に
     * 状態が変わったかを検証して結果をダイアログで表示する。
     * 無効化は hide 方式を先に試し、状態が変わらなければ disable-user
     * 方式にフォールバックする。
     */
    private void runPackageToggle(final String pkg, final boolean disable) {
        final String label = disable ? "無効化" : "有効化";
        final Runnable refreshState = () -> fetchPackageState(pkg);
        AdbManager mgr = AdbManager.get(this);
        if (!mgr.isConnected()) {
            UiKit.showResult(this, label + "できませんでした",
                    "ADB 未接続のため実行できませんでした。",
                    "対象パッケージ:\n" + pkg, refreshState);
            return;
        }
        if (!disable) {
            execAndVerify(pkg, GlobalKeys.enableCommand(pkg), label, "", "",
                    new StringBuilder(), refreshState);
            return;
        }
        // 無効化は「無効」ではなく「無い」状態にできる方式から順に試す。
        // 実機調査で、DISABLED_USER 状態のときにシステム（pkg=android）が
        // 「アプリが無効に設定されているため、使用できません」トーストを
        // 出していることが分かったため。hide → ユーザー削除 → 従来方式。
        final StringBuilder log = new StringBuilder();
        mgr.execMarkedAsync(GlobalKeys.hideCommand(pkg), exec -> {
            if (exec == null) {
                UiKit.showResult(this, label + "に失敗しました",
                        "ADB 未接続のため実行できませんでした。",
                        "対象パッケージ:\n" + pkg, refreshState);
                return;
            }
            appendExecLog(log, "hide方式", GlobalKeys.hideCommand(pkg), exec);
            mgr.execMarkedAsync("dumpsys package " + pkg, dump -> {
                GlobalKeys.PackageStateResult vr = verifyDump(dump);
                if (vr.status == GlobalKeys.PackageState.HIDDEN
                        || vr.status == GlobalKeys.PackageState.NOT_FOUND) {
                    // NOT_FOUND は「hide されて dumpsys から見えなくなった」
                    // 場合を含むため、hide の成功として扱う（最終的な状態は
                    // ダイアログを閉じた後の再取得で pm list -u も使って判定する）
                    showToggleResult(pkg, label, GlobalKeys.hideCommand(pkg), exec, vr,
                            "hide方式", "", log.toString(), refreshState);
                } else {
                    tryUninstallUser(pkg, label, log, refreshState);
                }
            });
        });
    }

    /** 無効化チェーンの第2段: pm uninstall --user 0（ユーザー削除方式）。 */
    private void tryUninstallUser(final String pkg, final String label,
                                  final StringBuilder log, final Runnable refreshState) {
        AdbManager mgr = AdbManager.get(this);
        mgr.execMarkedAsync(GlobalKeys.uninstallUserCommand(pkg), exec -> {
            if (exec == null) {
                UiKit.showResult(this, label + "に失敗しました",
                        "ADB 未接続のため実行できませんでした。",
                        "対象パッケージ:\n" + pkg, refreshState);
                return;
            }
            appendExecLog(log, "ユーザー削除方式",
                    GlobalKeys.uninstallUserCommand(pkg), exec);
            mgr.execMarkedAsync("dumpsys package " + pkg, dump -> {
                GlobalKeys.PackageStateResult vr = verifyDump(dump);
                if (vr.status == GlobalKeys.PackageState.NOT_INSTALLED_USER
                        || vr.status == GlobalKeys.PackageState.NOT_FOUND) {
                    showToggleResult(pkg, label, GlobalKeys.uninstallUserCommand(pkg),
                            exec, vr, "ユーザー削除方式", "", log.toString(),
                            refreshState);
                } else {
                    execAndVerify(pkg, GlobalKeys.disableUserCommand(pkg), label,
                            "disable-user方式（フォールバック）",
                            "hide方式・ユーザー削除方式では状態が変わらなかったため、"
                                    + "disable-user方式にフォールバックしました。",
                            log, refreshState);
                }
            });
        });
    }

    private static GlobalKeys.PackageStateResult verifyDump(AdbConnection.ExecResult dump) {
        return dump == null
                ? new GlobalKeys.PackageStateResult(
                        GlobalKeys.PackageState.UNKNOWN, -1, "")
                : GlobalKeys.verifyPackageState(dump.output);
    }

    /** 試した方式の記録（コマンドと生の出力）を結果ダイアログ用に貯める。 */
    private static void appendExecLog(StringBuilder log, String method, String command,
                                      AdbConnection.ExecResult exec) {
        log.append("■ ").append(method).append("\n");
        log.append("コマンド: ").append(command).append("\n");
        log.append("終了コード: ");
        log.append(exec.markerSeen ? String.valueOf(exec.exitCode) : "（未確認）");
        log.append("\n");
        String out = exec.output == null ? "" : exec.output.trim();
        log.append("出力: ").append(out.isEmpty() ? "（なし）" : out).append("\n\n");
    }

    private void execAndVerify(final String pkg, final String command, final String label,
                                 final String methodLabel, final String detailNote,
                                 final StringBuilder log, final Runnable refreshState) {
        AdbManager mgr = AdbManager.get(this);
        mgr.execMarkedAsync(command, exec -> {
            if (exec == null) {
                UiKit.showResult(this, label + "に失敗しました",
                        "ADB 未接続のため実行できませんでした。",
                        "対象パッケージ:\n" + pkg + "\n\n実行コマンド:\n" + command,
                        refreshState);
                return;
            }
            appendExecLog(log, methodLabel.isEmpty() ? "有効化" : methodLabel,
                    command, exec);
            mgr.execMarkedAsync("dumpsys package " + pkg, dump -> {
                GlobalKeys.PackageStateResult vr = verifyDump(dump);
                showToggleResult(pkg, label, command, exec, vr, methodLabel, detailNote,
                        log.toString(), refreshState);
            });
        });
    }

    private void showToggleResult(String pkg, String label, String command,
                                  AdbConnection.ExecResult exec,
                                  GlobalKeys.PackageStateResult vr,
                                  String methodLabel, String detailNote,
                                  String execLog,
                                  Runnable refreshState) {
        boolean disable = "無効化".equals(label);
        boolean ok;
        String shortMsg;
        // 通常モードでも「どの方式で、どういう状態になったか」が分かるよう、
        // 要約に方式と状態を含める（トースト対策の成否判定に必要）。
        switch (vr.status) {
            case DISABLED_USER:
                ok = disable;
                shortMsg = disable
                        ? "無効化できました（" + methodLabel + "：ユーザー無効化）"
                        : "まだ無効化されたままです。";
                break;
            case HIDDEN:
                ok = disable;
                shortMsg = disable
                        ? "無効化できました（hide方式：パッケージを非表示にしました）"
                        : "まだ無効化されたままです。";
                break;
            case NOT_INSTALLED_USER:
                ok = disable;
                shortMsg = disable
                        ? "無効化できました（ユーザー削除方式：ユーザーの"
                                + "アプリ一覧から外しました）"
                        : "まだ無効化されたままです。";
                break;
            case ENABLED_OR_DEFAULT:
                ok = !disable;
                shortMsg = disable
                        ? "状態が変わっていませんでした。"
                        : "有効化できました。";
                break;
            case NOT_FOUND:
                // 無効化の直後に限っては「見えなくなった」成功扱い
                ok = disable;
                shortMsg = disable
                        ? "無効化できました（" + methodLabel
                                + "：パッケージが見えなくなりました）"
                        : "パッケージが見つかりませんでした。";
                break;
            default:
                ok = false;
                shortMsg = "状態を判定できませんでした。";
                break;
        }

        StringBuilder detail = new StringBuilder();
        if (detailNote != null && !detailNote.isEmpty()) {
            detail.append(detailNote).append("\n\n");
        }
        if (execLog != null && !execLog.isEmpty()) {
            detail.append("試した方式の記録:\n").append(execLog);
        }
        detail.append("対象パッケージ:\n").append(pkg).append("\n\n");
        detail.append("実行コマンド:\n").append(command).append("\n\n");
        detail.append("終了コード: ");
        if (exec.markerSeen) {
            detail.append(exec.exitCode);
        } else if (exec.timedOut) {
            detail.append("不明（タイムアウト。完了を確認できませんでした）");
        } else {
            detail.append("不明（完了マーカー未受信。完了を確認できませんでした）");
        }
        detail.append("\n\n出力:\n");
        detail.append(exec.output.trim().isEmpty() ? "（出力なし）" : exec.output.trim());
        detail.append("\n\n検証（dumpsys package の User 0 の状態）:\n");
        switch (vr.status) {
            case DISABLED_USER:
                detail.append("User 0: enabled=3 / DISABLED_USER（ユーザー無効化）");
                break;
            case HIDDEN:
                detail.append("User 0: hidden=true（非表示）");
                break;
            case ENABLED_OR_DEFAULT:
                detail.append("User 0: enabled=").append(vr.enabledValue)
                        .append("（有効）");
                break;
            case NOT_FOUND:
                detail.append("パッケージが見つかりませんでした。");
                if (!vr.excerpt.isEmpty()) {
                    detail.append("dumpsys の出力: ").append(vr.excerpt);
                }
                break;
            default:
                detail.append("判定できませんでした");
                if (vr.enabledValue >= 0) {
                    detail.append("（User 0: enabled=").append(vr.enabledValue)
                            .append(" は想定外の値です）");
                } else {
                    detail.append("（User 0 の enabled 値が読めませんでした）");
                }
                detail.append("。dumpsys の抜粋:\n")
                        .append(vr.excerpt.isEmpty() ? "（抜粋なし）" : vr.excerpt);
                break;
        }

        UiKit.showResult(this, label + "の結果",
                (ok ? "✓ " : "✗ ") + shortMsg, detail.toString(), refreshState);
    }
}
