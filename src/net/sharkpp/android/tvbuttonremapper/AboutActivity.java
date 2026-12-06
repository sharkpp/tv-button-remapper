package net.sharkpp.android.tvbuttonremapper;

import android.app.Activity;
import android.content.pm.PackageInfo;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/**
 * バージョン情報画面: バージョン（名前とビルド番号）、コピーライト、
 * GitHub リポジトリの URL とその QR コード、アプリ ID を表示する。
 * QR コード画像はビルド時に生成して res/drawable/github_qr.png に
 * 同梱したもの（生成には segno を使用。About 画面では drawable を
 * リソース ID 参照ではなく getIdentifier で引く。これは手組みビルドで
 * R クラスを生成していないため）。
 */
public class AboutActivity extends Activity {

    public static final String GITHUB_URL = "https://github.com/sharkpp/tv-button-remapper";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 32, 48, 32);
        root.setBackgroundColor(UiKit.BG);

        root.addView(UiKit.header(this, "バージョン情報"));

        String versionName = "?";
        long versionCode = 0;
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            versionName = pi.versionName;
            versionCode = pi.getLongVersionCode();
        } catch (Exception ignored) {
        }

        root.addView(UiKit.text(this, "TV Button Remapper", 26, Color.WHITE));
        root.addView(UiKit.text(this,
                "バージョン " + versionName + "（ビルド " + versionCode + "）",
                17, Color.LTGRAY));
        root.addView(UiKit.text(this,
                "ビルド日時: " + BuildInfo.BUILD_TIME, 15, Color.LTGRAY));
        root.addView(UiKit.text(this,
                "アプリ ID: " + getPackageName(), 15, Color.LTGRAY));
        root.addView(UiKit.text(this,
                "Copyright © 2026 sharkpp", 15, Color.LTGRAY));

        root.addView(UiKit.text(this, "GitHub リポジトリ", 16, UiKit.ACCENT));
        root.addView(UiKit.text(this, GITHUB_URL, 16, Color.WHITE));

        int qrId = getResources().getIdentifier("github_qr", "drawable", getPackageName());
        if (qrId != 0) {
            ImageView qr = new ImageView(this);
            qr.setImageResource(qrId);
            int size = (int) (220 * getResources().getDisplayMetrics().density);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            lp.gravity = Gravity.CENTER_HORIZONTAL;
            lp.setMargins(0, 16, 0, 16);
            qr.setLayoutParams(lp);
            qr.setBackgroundColor(Color.WHITE);
            root.addView(qr);
            root.addView(UiKit.text(this,
                    "（QRコードを読み取ると GitHub リポジトリが開きます）",
                    13, Color.GRAY));
        }

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }
}
