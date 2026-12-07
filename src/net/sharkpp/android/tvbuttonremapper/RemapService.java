package net.sharkpp.android.tvbuttonremapper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * 常駐サービス: ADB 接続と入力デバイス監視（cat のバイナリストリーム）を維持し、
 * 登録済みスキャンコードが来たら割当先アプリを起動する。
 */
public class RemapService extends Service {

    private static final String TAG = "ButtonRemap/Service";
    private static final String CHANNEL_ID = "remap_service";
    private static final int NOTIFICATION_ID = 1;
    private static final long DEBOUNCE_MS = 400;

    private String lastScan = null;
    private long lastScanAt = 0;

    /** 「押したときだけ抑制」で、抑制を解除するまでの時間（トースト表示時間より長く取る）。 */
    private static final long TOAST_RESTORE_MS = 3500;

    private final android.os.Handler mainHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());

    /** 抑制の一時解除。モードが変わっていたら何もしない。 */
    private final Runnable toastRestoreRunnable = () -> {
        if (Settings.toastSuppressMode(this) == Settings.TOAST_MODE_ON_PRESS) {
            ToastSuppressor.apply(this, false);
        }
    };

    private final AdbManager.ScanListener scanListener = (scan, keyName) -> {
        // トースト抑制（押したときだけ）: システムのトースト表示と
        // 競争になるため、起動処理より先に抑制をかける。押すたびに
        // 解除タイマーを引き直す（デバウンスより前で処理する）。
        if (Settings.toastSuppressMode(this) == Settings.TOAST_MODE_ON_PRESS
                && ServiceButtons.isServiceScan(scan)) {
            ToastSuppressor.apply(this, true);
            mainHandler.removeCallbacks(toastRestoreRunnable);
            mainHandler.postDelayed(toastRestoreRunnable, TOAST_RESTORE_MS);
        }
        long now = System.currentTimeMillis();
        if (scan.equals(lastScan) && now - lastScanAt < DEBOUNCE_MS) return;
        lastScan = scan;
        lastScanAt = now;
        String pkg = MappingStore.lookupPackage(this, scan);
        if (pkg != null && !pkg.isEmpty()) {
            int delayMs = Settings.launchDelayMs(this);
            Log.i(TAG, "scan " + scan + " -> launch " + pkg
                    + " (delay " + delayMs + "ms)");
            if (delayMs > 0) {
                // 上書きモード: 元のアプリの起動が先に処理されるよう
                // 少し待ってから割り当てアプリを前面に出す
                mainHandler.postDelayed(
                        () -> AdbManager.get(this).launchApp(pkg), delayMs);
            } else {
                AdbManager.get(this).launchApp(pkg);
            }
        }
    };

    private final AdbManager.StateListener stateListener = (state, detail) -> {
        updateNotification(state);
        if (state == AdbManager.State.CONNECTED) {
            // 接続が張れたタイミングで抑制モードを反映する
            // （常時=抑制、それ以外は解除状態に初期化する）
            ToastSuppressor.applyForMode(this);
        }
    };

    public static void start(Context ctx) {
        Intent it = new Intent(ctx, RemapService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.startForegroundService(it);
        } else {
            ctx.startService(it);
        }
    }

    /** ハートビート間隔。プロセスが終了させられてもこのアラームで復活を試みる。 */
    private static final long HEARTBEAT_MS = 15 * 60_000;
    /** タスク終了時の復活アラームまでの遅延。 */
    private static final long REVIVE_AFTER_TASK_REMOVED_MS = 10_000;

    /** 次のハートビートアラームを予約する（ReviveReceiver の自己連鎖用）。 */
    public static void scheduleHeartbeat(Context ctx) {
        scheduleRevive(ctx, HEARTBEAT_MS);
    }

    /**
     * 復活アラームを予約する（同じ PendingIntent で上書きされるため多重化しない）。
     * アラームが発火すると ReviveReceiver がサービス開始を試みる。
     * プロセスが生きていれば onStartCommand が次のハートビートを予約し直す。
     */
    public static void scheduleRevive(Context ctx, long delayMs) {
        try {
            android.app.AlarmManager am = (android.app.AlarmManager)
                    ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent it = new Intent(ctx, ReviveReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, it, flags);
            long at = android.os.SystemClock.elapsedRealtime() + delayMs;
            // 正確なアラーム（exact）で発火したレシーバーは、Android 12 の
            // 「バックグラウンドからの FGS 起動制限」の例外になるため、
            // 使える環境では exact を優先する（権限が無い場合は従来方式）。
            boolean exactDone = false;
            if (Build.VERSION.SDK_INT >= 31) {
                try {
                    if (am.canScheduleExactAlarms()) {
                        am.setExactAndAllowWhileIdle(
                                android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
                                at, pi);
                        exactDone = true;
                    }
                } catch (SecurityException se) {
                    Log.w(TAG, "exact alarm not allowed, falling back", se);
                }
            }
            if (!exactDone) {
                if (Build.VERSION.SDK_INT >= 23) {
                    am.setAndAllowWhileIdle(
                            android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
                } else {
                    am.set(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "failed to schedule revive alarm", e);
        }
    }

    /**
     * 画面 ON（テレビの電源投入）の受け口。プロセスが生きているのに
     * 接続が止まっている場合の復帰キックと、診断用の記録を兼ねる。
     * プロセス自体が終了させられている場合は登録自体が無いため、
     * イベント履歴に SCREEN_ON が残っているかどうかで
     * 「プロセスは生きていたか」を切り分けられる。
     */
    private final android.content.BroadcastReceiver screenOnReceiver =
            new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    EventLog.record(RemapService.this, "SCREEN_ON");
                    AdbManager.get(RemapService.this).start();
                }
            };

    @Override
    public void onCreate() {
        super.onCreate();
        AdbManager.recordServiceStart(this);
        EventLog.record(this, "SERVICE_CREATE");
        createChannel();
        startForeground(NOTIFICATION_ID, buildNotification(AdbManager.State.DISCONNECTED));
        AdbManager mgr = AdbManager.get(this);
        mgr.addScanListener(scanListener);
        mgr.addStateListener(stateListener);
        mgr.start();
        registerReceiver(screenOnReceiver,
                new android.content.IntentFilter(Intent.ACTION_SCREEN_ON));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        AdbManager.get(this).start();
        scheduleRevive(this, HEARTBEAT_MS);
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // アプリがタスクから外されても常駐を続けるため、復活を予約する
        scheduleRevive(this, REVIVE_AFTER_TASK_REMOVED_MS);
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        try {
            unregisterReceiver(screenOnReceiver);
        } catch (Exception ignored) {
        }
        AdbManager mgr = AdbManager.get(this);
        mgr.removeScanListener(scanListener);
        mgr.removeStateListener(stateListener);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void updateNotification(AdbManager.State state) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification(state));
    }

    private Notification buildNotification(AdbManager.State state) {
        Intent open = new Intent(this, MainActivity.class);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, flags);
        String text;
        switch (state) {
            case CONNECTED: text = "ADB接続済み・キー監視中"; break;
            case CONNECTING: text = "ADB接続中…"; break;
            default: text = "ADB未接続（再接続を試行中）";
        }
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        return b.setContentTitle("TV Button Remapper")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "常駐サービス", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("キー監視の常駐通知");
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }
}
