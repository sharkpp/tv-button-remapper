package net.sharkpp.android.tvbuttonremapper.adb;

import java.util.Random;

/**
 * シェルコマンドの完了を「マーカー行」で確実に検出するためのユーティリティ。
 *
 * コマンド本体の後ろに `; echo <token>$?` を付けて実行し、出力に
 * `<token><終了コード>` の行が現れた時点で完了とする。ストリームの
 * クローズだけを完了（成功）扱いしないための仕組みで、終了コードも
 * 併せて取得できる。token は実行ごとにランダム生成し、コマンド自体の
 * 出力と衝突しないようにする。
 *
 * Android 依存なし（JVM 単体テスト対象）。
 */
public final class MarkedShell {

    private MarkedShell() {
    }

    /** マーカー用トークンを生成する（例: __TVBR_RC_1a2b3c__）。 */
    public static String newToken() {
        long v = new Random().nextLong() & 0xffffffL;
        return "__TVBR_RC_" + Long.toHexString(v) + "__";
    }

    /** コマンドにマーカー echo を付加する。 */
    public static String wrapCommand(String command, String token) {
        return command + "; echo " + token + "$?";
    }

    /**
     * ストリーム出力を蓄積し、マーカー行の到着を検出するアキュムレータ。
     * データは任意の境界で分割されて届く前提で、feed() のたびに再走査する。
     */
    public static final class Accumulator {
        private final String token;
        private final StringBuilder buf = new StringBuilder();
        private boolean complete = false;
        private int exitCode = -1;
        private String output = "";

        public Accumulator(String token) {
            this.token = token;
        }

        public synchronized void feed(String chunk) {
            if (complete || chunk == null || chunk.isEmpty()) return;
            buf.append(chunk);
            scan(false);
        }

        /** ストリームが閉じたときに呼ぶ。末尾のマーカー（改行なし）も拾う。 */
        public synchronized void finish() {
            if (!complete) scan(true);
        }

        private void scan(boolean endOfStream) {
            String s = buf.toString();
            int idx = s.indexOf(token);
            if (idx < 0) return;
            int i = idx + token.length();
            int j = i;
            while (j < s.length() && Character.isDigit(s.charAt(j))) j++;
            if (j == i) return; // 終了コードの数字がまだ届いていない
            boolean terminated = j < s.length()
                    && (s.charAt(j) == '\n' || s.charAt(j) == '\r');
            if (!terminated && !endOfStream) return; // 続きが来るかもしれない
            try {
                exitCode = Integer.parseInt(s.substring(i, j));
            } catch (NumberFormatException e) {
                return;
            }
            // 出力 = マーカー行より前（直前の改行は取り除く）
            int outEnd = idx;
            while (outEnd > 0 && (s.charAt(outEnd - 1) == '\n' || s.charAt(outEnd - 1) == '\r')) {
                outEnd--;
            }
            output = s.substring(0, outEnd);
            complete = true;
        }

        public synchronized boolean isComplete() {
            return complete;
        }

        /** マーカー受信時の終了コード。未完了なら -1。 */
        public synchronized int exitCode() {
            return exitCode;
        }

        /** マーカー行を除いたコマンド出力。未完了なら蓄積分そのもの。 */
        public synchronized String output() {
            return complete ? output : buf.toString();
        }
    }
}
