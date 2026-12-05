package net.sharkpp.android.tvbuttonremapper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 復活アラームの受け口。RemapService が予約したハートビート／復活
 * アラームが発火したら、サービスの開始を試みる（プロセスが終了させ
 * られていても、ここから起こし直す）。
 * Android 12 のバックグラウンドからの FGS 起動制限で失敗する場合は
 * 次回アプリを開いたときに開始される。
 */
public class ReviveReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            RemapService.start(context);
        } catch (Exception e) {
            Log.w("ButtonRemap/Revive", "failed to restart service", e);
        }
    }
}
