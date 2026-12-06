package net.sharkpp.android.tvbuttonremapper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * テレビ再起動後に常駐サービスを再開する。
 * 注意: adbd が接続を受け付けるかどうかは、開発者向けオプションの
 * 「ADBデバッグ」設定に従う。OFF になっていると再接続できない
 * （サービス側は再接続リトライを続ける）。
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            EventLog.record(context, "BOOT_COMPLETED");
            try {
                RemapService.start(context);
            } catch (Exception e) {
                // Android 12 のバックグラウンドからの FGS 起動制限等で
                // 失敗する場合は、次回アプリを開いたときに開始される。
                Log.w("ButtonRemap/Boot", "failed to start service on boot", e);
            }
            // 直接開始が制限で失敗しても、正確なアラーム経由なら
            // 起動できる場合があるため、少し後の復活アラームも予約する。
            RemapService.scheduleRevive(context, 15_000);
        }
    }
}
