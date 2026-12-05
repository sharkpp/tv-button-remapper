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

    private final AdbManager.ScanListener scanListener = (scan, keyName) -> {
        long now = System.currentTimeMillis();
        if (scan.equals(lastScan) && now - lastScanAt < DEBOUNCE_MS) return;
        lastScan = scan;
        lastScanAt = now;
        String pkg = MappingStore.lookupPackage(this, scan);
        if (pkg != null && !pkg.isEmpty()) {
            Log.i(TAG, "scan " + scan + " -> launch " + pkg);
            AdbManager.get(this).launchApp(pkg);
        }
    };

    private final AdbManager.StateListener stateListener = (state, detail) -> updateNotification(state);

    public static void start(Context ctx) {
        Intent it = new Intent(ctx, RemapService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.startForegroundService(it);
        } else {
            ctx.startService(it);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        startForeground(NOTIFICATION_ID, buildNotification(AdbManager.State.DISCONNECTED));
        AdbManager mgr = AdbManager.get(this);
        mgr.addScanListener(scanListener);
        mgr.addStateListener(stateListener);
        mgr.start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        AdbManager.get(this).start();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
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
