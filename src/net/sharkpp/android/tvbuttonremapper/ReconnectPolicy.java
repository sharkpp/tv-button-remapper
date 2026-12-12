package net.sharkpp.android.tvbuttonremapper;

/**
 * 再接続の待ち時間ポリシー（純粋ロジック、JVM テスト対象）。
 *
 * 実機ログ（2026-12-13 朝）で、待機中はリモコンが入力デバイスとして
 * 消え（cat /dev/input/event4 が "No such file or directory" で即死）、
 * 接続→即死→再接続を一晩繰り返していたことが分かった（接続 2217 回）。
 * 画面が消えている間はキーが押されることもないので、再接続間隔を
 * 段階的に空けて無駄な接続を減らす。画面 ON のときは AdbManager.kick()
 * で待ちを打ち切って即再接続するので、起床時の復帰は遅れない。
 * 画面が点いている間は従来どおり短い間隔（最大5秒）で再接続し、
 * リモコンの復帰直後のキー押下を取りこぼさないようにする。
 */
public final class ReconnectPolicy {

    /** 通常時の再接続間隔の初期値。 */
    public static final long NORMAL_INITIAL_MS = 1_000;
    /** 通常時の再接続間隔の上限。 */
    public static final long NORMAL_MAX_MS = 5_000;
    /** 待機中（画面OFF）の再接続間隔の初期値。 */
    public static final long STANDBY_INITIAL_MS = 5_000;
    /** 待機中（画面OFF）の再接続間隔の上限。画面ONで即打ち切られる。 */
    public static final long STANDBY_MAX_MS = 300_000;

    private ReconnectPolicy() {
    }

    /** 通常時の次の再接続間隔（倍々に増やして上限で止める）。 */
    public static long nextNormalMs(long currentMs) {
        if (currentMs <= 0) return NORMAL_INITIAL_MS;
        return Math.min(currentMs * 2, NORMAL_MAX_MS);
    }

    /** 待機中の次の再接続間隔（倍々に増やして上限で止める）。 */
    public static long nextStandbyMs(long previousStandbyMs) {
        if (previousStandbyMs <= 0) return STANDBY_INITIAL_MS;
        return Math.min(previousStandbyMs * 2, STANDBY_MAX_MS);
    }

    /**
     * 待機中用の長い間隔を使ってよいか。
     * 許可待ち（認証）の間隔は別管理なので対象外。画面が点いている
     * 間も対象外（キー押下を取りこぼさないため短い間隔を保つ）。
     */
    public static boolean shouldUseStandbyBackoff(boolean screenInteractive,
                                                  boolean authWait) {
        return !screenInteractive && !authWait;
    }
}
