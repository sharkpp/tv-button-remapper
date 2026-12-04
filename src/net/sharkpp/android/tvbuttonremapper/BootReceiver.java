package net.sharkpp.android.tvbuttonremapper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * テレビ再起動後に常駐サービスを再開する。
 * 注意: adbd の TCP モード（5555）はテレビの再起動で解除される場合があり、
 * その場合は PC から `adb tcpip 5555` の再実行が必要（サービス側は
 * 再接続リトライを続ける）。
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            try {
                RemapService.start(context);
            } catch (Exception e) {
                // Android 12 のバックグラウンドからの FGS 起動制限等で
                // 失敗する場合は、次回アプリを開いたときに開始される。
                Log.w("ButtonRemap/Boot", "failed to start service on boot", e);
            }
        }
    }
}
