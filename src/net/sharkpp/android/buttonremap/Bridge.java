package net.sharkpp.android.buttonremap;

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
 * ファイルブリッジ: デーモン（シェル権限）と共有する外部ファイル領域の読み書き。
 * 共有ディレクトリ: /sdcard/Android/data/net.sharkpp.android.buttonremap/files/
 * (= getExternalFilesDir(null))
 */
public class Bridge {

    public static File dir(Context ctx) {
        File d = ctx.getExternalFilesDir(null);
        if (d == null) d = ctx.getFilesDir();
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static File file(Context ctx, String name) {
        return new File(dir(ctx), name);
    }

    public static String readText(File f) {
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

    public static boolean writeText(File f, String text) {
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

    public static boolean appendText(File f, String text) {
        try {
            OutputStreamWriter w = new OutputStreamWriter(
                    new FileOutputStream(f, true), StandardCharsets.UTF_8);
            w.write(text);
            w.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ---------- mappings.json ----------

    public static List<Mapping> loadMappings(Context ctx) {
        List<Mapping> out = new ArrayList<>();
        String json = readText(file(ctx, "mappings.json"));
        if (json == null) return out;
        // 手書きパース: { ... } ブロックごとに "scan"/"name"/"package" の文字列値を拾う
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
            if (!m.scan.isEmpty()) out.add(m);
            i = end + 1;
        }
        return out;
    }

    public static boolean saveMappings(Context ctx, List<Mapping> list) {
        StringBuilder sb = new StringBuilder();
        sb.append("[\n");
        for (int i = 0; i < list.size(); i++) {
            Mapping m = list.get(i);
            sb.append("{\"scan\":\"").append(esc(m.scan))
              .append("\",\"name\":\"").append(esc(m.name))
              .append("\",\"package\":\"").append(esc(m.pkg)).append("\"}");
            if (i < list.size() - 1) sb.append(",");
            sb.append("\n");
        }
        sb.append("]\n");
        return writeText(file(ctx, "mappings.json"), sb.toString());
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

    /** "key" の直後にある文字列値を取り出す（\" \\ \n 等のエスケープを戻す）。 */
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

    // ---------- commands.txt ----------

    /** デーモンに実行させるシェルコマンドを1行追記する。 */
    public static boolean queueCommand(Context ctx, String command) {
        return appendText(file(ctx, "commands.txt"), command + "\n");
    }
}
