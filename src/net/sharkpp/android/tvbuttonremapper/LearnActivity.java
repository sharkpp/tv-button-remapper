package net.sharkpp.android.tvbuttonremapper;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.graphics.Color;

import java.util.List;

/**
 * ボタン追加（学習）: AdbManager の入力ストリーム（cat のバイナリ
 * レコード解析）から新しい MSC_SCAN を受け取り、マッピングを作成して
 * 編集画面へ進む。画面下部にストリーム診断情報も表示する。
 * 30秒でタイムアウト。BACKでキャンセル（Activityを閉じるだけ）。
 */
public class LearnActivity extends Activity {

    private static final int TIMEOUT_MS = 30000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView message;
    private long deadline;
    private boolean done = false;

    private final AdbManager.ScanListener scanListener = (scan, keyName) -> {
        handler.post(() -> {
            if (!done) {
                done = true;
                onCaptured(scan);
            }
        });
    };

    private final Runnable timeoutTick = new Runnable() {
        @Override
        public void run() {
            if (done) return;
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 0) {
                done = true;
                message.setText("タイムアウトしました。メイン画面に戻ります。");
                handler.postDelayed(() -> finish(), 1200);
                return;
            }
            AdbManager mgr = AdbManager.get(LearnActivity.this);
            boolean connected = mgr.isConnected();
            message.setText((connected
                    ? "リモコンのキーを押してください…"
                    : "ADB 未接続です。接続されるまで待っています…")
                    + "\n残り " + (remain / 1000) + " 秒（BACKでキャンセル）"
                    + "\n\n［診断］" + mgr.inputDiagnosticsText());
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(64, 64, 64, 64);
        root.setBackgroundColor(Color.rgb(18, 18, 22));

        message = new TextView(this);
        message.setTextSize(26);
        message.setTextColor(Color.WHITE);
        message.setGravity(Gravity.CENTER);
        root.addView(message);
        setContentView(root);

        deadline = System.currentTimeMillis() + TIMEOUT_MS;
        AdbManager.get(this).addScanListener(scanListener);
        handler.post(timeoutTick);
    }

    private void onCaptured(String scan) {
        List<Mapping> list = MappingStore.load(this);
        for (Mapping m : list) {
            if (m.scan.equals(scan)) {
                openEdit(scan); // 既に登録済みならその編集画面へ
                return;
            }
        }
        list.add(new Mapping(scan, "", ""));
        MappingStore.save(this, list);
        openEdit(scan);
    }

    private void openEdit(String scan) {
        Intent it = new Intent(this, EditActivity.class);
        it.putExtra("scan", scan);
        startActivity(it);
        finish();
    }

    @Override
    protected void onDestroy() {
        done = true;
        AdbManager.get(this).removeScanListener(scanListener);
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
