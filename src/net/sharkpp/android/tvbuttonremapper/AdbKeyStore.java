package net.sharkpp.android.tvbuttonremapper;

import android.content.Context;

import net.sharkpp.android.tvbuttonremapper.adb.AdbKey;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * ADB 認証鍵の永続化。アプリ内部ストレージに
 * 秘密鍵（PKCS8）と公開鍵（X.509）を通常ファイルで保持する。
 * 無ければ RSA 2048 を生成して保存する。
 */
public final class AdbKeyStore {

    private static final String PRIV_FILE = "adb_key.pkcs8";
    private static final String PUB_FILE = "adb_key.x509";
    private static final String COMMENT = "sharkpp@tvbuttonremapper";

    private static AdbKey cached;

    public static synchronized AdbKey load(Context ctx) throws Exception {
        if (cached != null) return cached;
        File priv = new File(ctx.getFilesDir(), PRIV_FILE);
        File pub = new File(ctx.getFilesDir(), PUB_FILE);
        if (priv.exists() && pub.exists()) {
            cached = AdbKey.fromEncoded(readAll(priv), readAll(pub), COMMENT);
        } else {
            cached = AdbKey.generate(COMMENT);
            writeAll(priv, cached.privateEncoded());
            writeAll(pub, cached.publicEncoded());
        }
        return cached;
    }

    private static byte[] readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            int n;
            while ((n = in.read(buf, off, buf.length - off)) > 0) off += n;
            return buf;
        } finally {
            in.close();
        }
    }

    private static void writeAll(File f, byte[] data) throws Exception {
        FileOutputStream out = new FileOutputStream(f);
        try {
            out.write(data);
        } finally {
            out.close();
        }
    }
}
