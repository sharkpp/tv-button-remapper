package net.sharkpp.android.tvbuttonremapper;

/**
 * XRJ-55X90J のリモコンのサービスボタン 8 個の MSC_SCAN コード
 * （2026-12-05 に実機の /dev/input/event4 で測定した値）。
 * これらのボタンを押すと、システムが「アプリが無効に設定されている
 * ため、使用できません」トーストを出すため、トースト抑制の
 * トリガー判定に使う。Android 依存なし（JVM 単体テスト可能）。
 */
public final class ServiceButtons {

    /** 押した順（Hulu, Netflix, U-NEXT, Prime Video, ABEMA, TSUTAYA, YouTube, My BRAVIA）。 */
    private static final String[] SCANS = {
            "000c04e6", // Hulu
            "000c0547", // Netflix
            "000c04e8", // U-NEXT
            "000c04ea", // Prime Video
            "000c04e7", // ABEMA
            "000c04e9", // TSUTAYA TV
            "000c04e5", // YouTube
            "000c04ed", // My BRAVIA
    };

    private ServiceButtons() {
    }

    /** スキャンコードがサービスボタンのものかどうか。 */
    public static boolean isServiceScan(String scan) {
        if (scan == null) return false;
        for (String s : SCANS) {
            if (s.equalsIgnoreCase(scan)) return true;
        }
        return false;
    }
}
