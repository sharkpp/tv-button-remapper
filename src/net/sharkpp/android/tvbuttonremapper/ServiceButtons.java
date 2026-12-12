package net.sharkpp.android.tvbuttonremapper;

/**
 * XRJ-55X90J のリモコンのサービスボタン 8 個の MSC_SCAN コードと、
 * 各ボタンが標準で起動するアプリのパッケージ名
 * （2026-12-05 に実機の /dev/input/event4 と logcat で測定した値）。
 * トースト抑制のトリガー判定と、起床時の推測上書き
 * （前面アプリから押されたボタンを逆引きする）に使う。
 * Android 依存なし（JVM 単体テスト可能）。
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

    /** SCANS と同じ並びで、各ボタンが標準で起動するアプリ。 */
    private static final String[] STOCK_PACKAGES = {
            "jp.happyon.android",                    // Hulu
            "com.netflix.ninja",                     // Netflix
            "jp.unext.tv.player",                    // U-NEXT
            "com.amazon.amazonvideo.livingroom",     // Prime Video
            "tv.abema",                              // ABEMA
            "jp.tmediahd.android.tsutaya_tv_atv",    // TSUTAYA TV
            "com.google.android.youtube.tv",         // YouTube
            "jp.sony.mybravia",                      // My BRAVIA
    };

    private ServiceButtons() {
    }

    /** スキャンコードがサービスボタンのものかどうか。 */
    public static boolean isServiceScan(String scan) {
        return stockPackageForScan(scan) != null;
    }

    /** スキャンコードに対応する標準アプリのパッケージ名。無ければ null。 */
    public static String stockPackageForScan(String scan) {
        if (scan == null) return null;
        for (int i = 0; i < SCANS.length; i++) {
            if (SCANS[i].equalsIgnoreCase(scan)) return STOCK_PACKAGES[i];
        }
        return null;
    }

    /** 標準アプリのパッケージ名に対応するスキャンコード。無ければ null。 */
    public static String scanForStockPackage(String pkg) {
        if (pkg == null) return null;
        for (int i = 0; i < STOCK_PACKAGES.length; i++) {
            if (STOCK_PACKAGES[i].equals(pkg)) return SCANS[i];
        }
        return null;
    }
}
