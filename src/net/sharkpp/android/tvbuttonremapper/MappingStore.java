package net.sharkpp.android.tvbuttonremapper;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * マッピングの保存先。v2 ではアプリ内部ストレージ（filesDir/mappings.json）に置く。
 * JSON の手書き生成／パースは v1 の Bridge と同形式
 * （[{"scan":"...","name":"...","package":"..."}]）。
 */
public final class MappingStore {

    private static final String FILE_NAME = "mappings.json";

    public static synchronized List<Mapping> load(Context ctx) {
        return parseJson(readText(file(ctx)));
    }

    public static synchronized boolean save(Context ctx, List<Mapping> list) {
        return writeText(file(ctx), toJson(list));
    }

    /**
     * マッピング一覧を JSON 文字列にする（内部保存とエクスポートで共用）。
     * 形式は内部ファイルと同一の配列形式:
     * [{"scan":"...","name":"...","package":"..."}]
     */
    public static String toJson(List<Mapping> list) {
        StringBuilder sb = new StringBuilder();
        sb.append("[\n");
        for (int i = 0; i < list.size(); i++) {
            Mapping m = list.get(i);
            sb.append("{\"scan\":\"").append(esc(m.scan))
              .append("\",\"name\":\"").append(esc(m.name))
              .append("\",\"package\":\"").append(esc(m.pkg))
              .append("\",\"keycode\":\"").append(esc(m.keyCode)).append("\"}");
            if (i < list.size() - 1) sb.append(",");
            sb.append("\n");
        }
        sb.append("]\n");
        return sb.toString();
    }

    /** JSON 文字列からマッピング一覧を読む（内部読み込みとインポートで共用）。 */
    public static List<Mapping> parseJson(String json) {
        List<Mapping> out = new ArrayList<>();
        if (json == null) return out;
        int i = 0;
        while (true) {
            int start = json.indexOf('{', i);
            if (start < 0) break;
            int end = json.indexOf('}', start);
            if (end < 0) break;
            String obj = json.substring(start, end + 1);
            Mapping m = new Mapping();
            m.scan = jsonString(obj, "scan");
            m.name = jsonString(obj, "name");
            m.pkg = jsonString(obj, "package");
            m.keyCode = jsonString(obj, "keycode");
            if (!m.scan.isEmpty()) out.add(m);
            i = end + 1;
        }
        return out;
    }

    /** スキャンコードから割当先パッケージを引く（未登録なら null）。 */
    public static String lookupPackage(Context ctx, String scan) {
        for (Mapping m : load(ctx)) {
            if (m.scan.equals(scan)) return m.pkg;
        }
        return null;
    }

    private static File file(Context ctx) {
        return new File(ctx.getFilesDir(), FILE_NAME);
    }

    private static String readText(File f) {
        if (f == null || !f.exists()) return null;
        try {
            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8));
            char[] buf = new char[4096];
            int n;
            while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
            br.close();
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean writeText(File f, String text) {
        try {
            OutputStreamWriter w = new OutputStreamWriter(
                    new FileOutputStream(f, false), StandardCharsets.UTF_8);
            w.write(text);
            w.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default: sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String jsonString(String obj, String key) {
        String pat = "\"" + key + "\"";
        int k = obj.indexOf(pat);
        if (k < 0) return "";
        int colon = obj.indexOf(':', k + pat.length());
        if (colon < 0) return "";
        int q = obj.indexOf('"', colon);
        if (q < 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = q + 1; i < obj.length(); i++) {
            char c = obj.charAt(i);
            if (c == '\\' && i + 1 < obj.length()) {
                char e = obj.charAt(++i);
                switch (e) {
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    default: sb.append(e);
                }
            } else if (c == '"') {
                break;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
