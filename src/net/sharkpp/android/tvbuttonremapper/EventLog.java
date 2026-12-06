package net.sharkpp.android.tvbuttonremapper;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 診断用のイベント履歴（永続化、直近 {@link #MAX_LINES} 件）。
 * 「長時間の電源オフ後にキーが効かない」ような、プロセスが終了
 * させられた後にしか分からない事象を後から追えるようにするため、
 * 起動・アラーム・接続の節目を時刻付きで残す。プロセスが死んで
 * いても SharedPreferences に残るので、次回アプリを開いたときに
 * 「何が起きて何が起きなかったか」を切り分けられる。
 */
public final class EventLog {

    private static final String PREFS = "event_log";
    private static final String KEY_LINES = "lines";
    private static final int MAX_LINES = 40;

    private EventLog() {
    }

    public static synchronized void record(Context ctx, String event) {
        try {
            SharedPreferences sp =
                    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            List<String> lines = new ArrayList<>();
            String old = sp.getString(KEY_LINES, "");
            if (old != null && !old.isEmpty()) {
                for (String s : old.split("\n")) lines.add(s);
            }
            String ts = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
                    .format(new Date());
            lines.add(ts + " " + event);
            while (lines.size() > MAX_LINES) lines.remove(0);
            StringBuilder sb = new StringBuilder();
            for (String s : lines) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(s);
            }
            sp.edit().putString(KEY_LINES, sb.toString()).apply();
        } catch (Exception ignored) {
            // 記録の失敗で本体の動作を止めない
        }
    }

    /** 診断表示用テキスト（新しいものが下）。未記録なら空文字。 */
    public static synchronized String text(Context ctx) {
        try {
            SharedPreferences sp =
                    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String s = sp.getString(KEY_LINES, "");
            return s == null ? "" : s;
        } catch (Exception e) {
            return "";
        }
    }
}
