package net.sharkpp.android.tvbuttonremapper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 復活アラームの受け口。RemapService が予約したハートビート／復活
 * アラームが発火したら、サービスの開始を試みる（プロセスが終了させ
 * られていても、ここから起こし直す）。
 * サービス開始が Android 12 の FGS 起動制限などで失敗しても、
 * アラームの連鎖自体は切れないよう、先に次のハートビートを予約して
 * から開始を試みる（従来は開始できたサービス側でしか次の予約を
 * しなかったため、1 回の失敗で連鎖が止まっていた）。
 */
public class ReviveReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        EventLog.record(context, "ALARM_FIRED");
        // 連鎖を先に繋いでから開始を試みる
        RemapService.scheduleHeartbeat(context);
        try {
            RemapService.start(context);
        } catch (Exception e) {
            EventLog.record(context, "ALARM_START_FAILED");
            Log.w("ButtonRemap/Revive", "failed to restart service", e);
        }
    }
}
