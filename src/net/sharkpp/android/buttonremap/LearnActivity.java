package net.sharkpp.android.buttonremap;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.List;

/**
 * ボタン追加（学習）: events.log の新しい MSC_SCAN を監視し、
 * 取得できたらそのスキャンコードでマッピングを作成して編集画面へ進む。
 * 30秒でタイムアウト。BACKでキャンセル（Activityを閉じるだけ）。
 */
public class LearnActivity extends Activity {

    private static final int TIMEOUT_MS = 30000;
    private static final int POLL_MS = 300;

    private final Handler handler = new Handler();
    private TextView message;
    private long baseLength = -1;
    private long deadline;
    private boolean done = false;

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
        message.setText("リモコンのキーを押してください…\n（BACKでキャンセル）");
        root.addView(message);
        setContentView(root);

        File log = Bridge.file(this, "events.log");
        baseLength = log.exists() ? log.length() : 0;
        deadline = System.currentTimeMillis() + TIMEOUT_MS;
        handler.post(poll);
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (done) return;
            String scan = readNewScan();
            if (scan != null) {
                done = true;
                onCaptured(scan);
                return;
            }
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 0) {
                done = true;
                message.setText("タイムアウトしました。メイン画面に戻ります。");
                handler.postDelayed(() -> finish(), 1200);
                return;
            }
            message.setText("リモコンのキーを押してください…\n残り " + (remain / 1000)
                    + " 秒（BACKでキャンセル）");
            handler.postDelayed(this, POLL_MS);
        }
    };

    /** 学習開始後に追記された events.log から最初の MSC_SCAN を拾う。 */
    private String readNewScan() {
        File log = Bridge.file(this, "events.log");
        if (!log.exists()) return null;
        if (log.length() < baseLength) baseLength = 0; // ローテーションされた場合
        String content = Bridge.readText(log);
        if (content == null) return null;
        // 開始時点より後ろの部分だけを見るため、行単位で総当たりし
        // 「開始前の内容」を含むファイル全体から末尾のイベントを取る簡易方式:
        // baseLength をバイト数ではなく開始時の末尾スキャンとして使う。
        String[] lines = content.split("\n");
        if (lines.length == 0) return null;
        // 学習開始時に記録した行数より増えていたら、その新しい行から探す
        int from = (int) Math.min(startLineCount, lines.length);
        for (int i = from; i < lines.length; i++) {
            String s = parseScan(lines[i]);
            if (s != null) {
                startLineCount = lines.length;
                return s;
            }
        }
        startLineCount = lines.length;
        return null;
    }

    private long startLineCount = -1;

    private String parseScan(String line) {
        int idx = line.indexOf("MSC_SCAN");
        if (idx < 0) return null;
        String rest = line.substring(idx + "MSC_SCAN".length()).trim();
        if (rest.isEmpty()) return null;
        return rest.split("\\s+")[0];
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (startLineCount < 0) {
            String content = Bridge.readText(Bridge.file(this, "events.log"));
            startLineCount = (content == null) ? 0 : content.split("\n").length;
        }
    }

    private void onCaptured(String scan) {
        List<Mapping> list = Bridge.loadMappings(this);
        for (Mapping m : list) {
            if (m.scan.equals(scan)) {
                // 既に登録済みならその編集画面へ
                openEdit(scan);
                return;
            }
        }
        list.add(new Mapping(scan, "", ""));
        Bridge.saveMappings(this, list);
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
        super.onDestroy();
        done = true;
        handler.removeCallbacksAndMessages(null);
    }
}
