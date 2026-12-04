package net.sharkpp.android.tvbuttonremapper.adb;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * ADB ワイヤプロトコルのメッセージ（24バイトヘッダ＋ペイロード）。
 * 全てリトルエンディアン。チェックサムはペイロード各バイトの単純合計。
 * Android 依存なし（JVM単体テスト可能）。
 */
public final class AdbMessage {

    public static final int A_SYNC = 0x434e5953; // "SYNC"
    public static final int A_CNXN = 0x4e584e43; // "CNXN"
    public static final int A_AUTH = 0x48545541; // "AUTH"
    public static final int A_OPEN = 0x4e45504f; // "OPEN"
    public static final int A_OKAY = 0x59414b4f; // "OKAY"
    public static final int A_CLSE = 0x45534c43; // "CLSE"
    public static final int A_WRTE = 0x45545257; // "WRTE"

    public static final int A_VERSION = 0x01000000;
    public static final int MAX_PAYLOAD = 256 * 1024;

    public static final int AUTH_TOKEN = 1;
    public static final int AUTH_SIGNATURE = 2;
    public static final int AUTH_RSAPUBLICKEY = 3;

    public static final int HEADER_LENGTH = 24;

    public final int command;
    public final int arg0;
    public final int arg1;
    public final byte[] data; // null 可（長さ0として扱う）

    public AdbMessage(int command, int arg0, int arg1, byte[] data) {
        this.command = command;
        this.arg0 = arg0;
        this.arg1 = arg1;
        this.data = data;
    }

    public AdbMessage(int command, int arg0, int arg1, String data) {
        this(command, arg0, arg1, data == null ? null : utf8(data));
    }

    public int dataLength() {
        return data == null ? 0 : data.length;
    }

    /** ADBのチェックサム: ペイロード全バイトの合計（mod 2^32）。 */
    public static int checksum(byte[] data) {
        long sum = 0;
        if (data != null) {
            for (byte b : data) sum += (b & 0xffL);
        }
        return (int) sum;
    }

    public static int magic(int command) {
        return command ^ 0xffffffff;
    }

    public byte[] toBytes() {
        byte[] out = new byte[HEADER_LENGTH + dataLength()];
        putIntLE(out, 0, command);
        putIntLE(out, 4, arg0);
        putIntLE(out, 8, arg1);
        putIntLE(out, 12, dataLength());
        putIntLE(out, 16, checksum(data));
        putIntLE(out, 20, magic(command));
        if (data != null) {
            System.arraycopy(data, 0, out, HEADER_LENGTH, data.length);
        }
        return out;
    }

    public void writeTo(OutputStream out) throws IOException {
        out.write(toBytes());
        out.flush();
    }

    /** ストリームから1メッセージ読む。EOFやマジック不一致は IOException。 */
    public static AdbMessage read(InputStream in) throws IOException {
        byte[] header = readFully(in, HEADER_LENGTH);
        int command = getIntLE(header, 0);
        int arg0 = getIntLE(header, 4);
        int arg1 = getIntLE(header, 8);
        int length = getIntLE(header, 12);
        int crc = getIntLE(header, 16);
        int magic = getIntLE(header, 20);
        if (magic != magic(command)) {
            throw new IOException("bad magic for command " + Integer.toHexString(command));
        }
        if (length < 0 || length > 1024 * 1024) {
            throw new IOException("bad payload length " + length);
        }
        byte[] data = length == 0 ? new byte[0] : readFully(in, length);
        if (checksum(data) != crc) {
            throw new IOException("bad checksum");
        }
        return new AdbMessage(command, arg0, arg1, data);
    }

    private static byte[] readFully(InputStream in, int n) throws IOException {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r < 0) throw new EOFException("eof after " + off + "/" + n + " bytes");
            off += r;
        }
        return buf;
    }

    public static void putIntLE(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
        b[off + 2] = (byte) (v >> 16);
        b[off + 3] = (byte) (v >> 24);
    }

    public static int getIntLE(byte[] b, int off) {
        return (b[off] & 0xff)
                | ((b[off + 1] & 0xff) << 8)
                | ((b[off + 2] & 0xff) << 16)
                | ((b[off + 3] & 0xff) << 24);
    }

    static byte[] utf8(String s) {
        try {
            return s.getBytes("UTF-8");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public String dataString() {
        if (data == null) return "";
        try {
            return new String(data, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }
}
