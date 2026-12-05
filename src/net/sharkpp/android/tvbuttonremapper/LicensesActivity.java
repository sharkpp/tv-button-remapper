package net.sharkpp.android.tvbuttonremapper;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/**
 * 使用コンポーネントのライセンス表示画面。
 * 本アプリはサードパーティ製のランタイムライブラリを使用しておらず、
 * ADB クライアントや入力イベントパーサは独自実装。プラットフォーム
 * （Android / AOSP）と、ビルド時にのみ使う QR コード生成ツールについて
 * 記載する。
 */
public class LicensesActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 32, 48, 32);
        root.setBackgroundColor(UiKit.BG);

        root.addView(UiKit.header(this, "ライセンス"));

        root.addView(UiKit.text(this, "■ TV Button Remapper 本体", 18, UiKit.ACCENT));
        root.addView(UiKit.text(this,
                "Copyright © 2026 sharkpp\n"
                        + "ADB クライアント、入力イベントパーサ、グローバルキー解析などは"
                        + "本アプリのために独自に実装したもので、サードパーティ製の"
                        + "ランタイムライブラリは使用していません。",
                14, Color.LTGRAY));

        root.addView(UiKit.text(this, "■ Android プラットフォーム (AOSP)", 18, UiKit.ACCENT));
        root.addView(UiKit.text(this,
                "本アプリは Android のフレームワーク API の上で動作します。\n"
                        + "Android Open Source Project\n"
                        + "Licensed under the Apache License, Version 2.0\n"
                        + "https://www.apache.org/licenses/LICENSE-2.0\n\n"
                        + "Apache License 2.0 の要旨: ソフトウェアは「現状のまま」"
                        + "提供され、明示・黙示を問わずいかなる保証もありません。"
                        + "再配布する場合は著作権表示とライセンス文を含める必要が"
                        + "あります。全文は上記 URL を参照してください。",
                14, Color.LTGRAY));

        root.addView(UiKit.text(this, "■ QR コード画像（ビルド時のみ使用）", 18, UiKit.ACCENT));
        root.addView(UiKit.text(this,
                "バージョン情報画面の QR コード画像は、ビルド時に segno で"
                        + "生成したものです。segno はアプリには含まれません。\n"
                        + "segno — Copyright © 2016-2024 Lars Heuer\n"
                        + "Licensed under the BSD 3-Clause License\n"
                        + "https://github.com/heuer/segno",
                14, Color.LTGRAY));

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }
}
