package local.wud.monitor;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.security.GeneralSecurityException;

public final class WudNotifications extends Service {
    private static final String SERVICE_CHANNEL = "wud_connection";
    private static final String ALERT_CHANNEL = "wud_status";
    private static final String STOP = "local.wud.monitor.STOP_ALERTS";
    private static final int SERVICE_ID = 27;
    private static final int ALERT_ID = 28;
    private Thread worker;

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        if (intent != null && STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (worker != null) return START_NOT_STICKY;
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(SERVICE_CHANNEL,
                getString(R.string.alert_connection), NotificationManager.IMPORTANCE_LOW));
        manager.createNotificationChannel(new NotificationChannel(ALERT_CHANNEL,
                getString(R.string.alert_channel), NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, WudNotifications.class).setAction(STOP),
                PendingIntent.FLAG_IMMUTABLE);
        startForeground(SERVICE_ID, new Notification.Builder(this, SERVICE_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.alert_connection))
                .setContentText(getString(R.string.alert_connection_detail))
                .setContentIntent(openApp())
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, getString(R.string.stop_alerts), stop).build())
                .build());
        worker = new Thread(() -> receive(manager), "WUD status alerts");
        worker.start();
        return START_NOT_STICKY;
    }

    private void receive(NotificationManager manager) {
        final String token;
        try {
            token = new ConnectionSettings(this).token();
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            stopSelf();
            return;
        }
        if (token.isEmpty()) {
            stopSelf();
            return;
        }
        String last = "";
        int retryDelay = 3000;
        while (!Thread.currentThread().isInterrupted()) {
            try {
                JSONObject event = WudHost.json("/api/events?after=" + last, token, 32000);
                String id = event.getString("id");
                if (!id.matches("[0-9a-f]{64}")) throw new IOException("Invalid event ID");
                if (Thread.currentThread().isInterrupted()) return;
                if (!last.isEmpty() && !last.equals(id) && manager.areNotificationsEnabled()) {
                    manager.notify(ALERT_ID, new Notification.Builder(this, ALERT_CHANNEL)
                            .setSmallIcon(R.drawable.ic_notification)
                            .setContentTitle(getString(R.string.alert_title))
                            .setContentText(event.getString("summary"))
                            .setContentIntent(openApp())
                            .setAutoCancel(true)
                            .build());
                }
                last = id;
                retryDelay = 3000;
            } catch (WudHost.Rejected e) {
                if (e.status == 401 || e.status == 403) {
                    stopSelf();
                    return;
                }
                if (!backOff(retryDelay)) return;
                retryDelay = Math.min(retryDelay * 2, 60000);
            } catch (IOException | JSONException e) {
                if (!backOff(retryDelay)) return;
                retryDelay = Math.min(retryDelay * 2, 60000);
            }
        }
    }

    private boolean backOff(int delay) {
        try {
            Thread.sleep(delay);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private PendingIntent openApp() {
        return PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        if (worker != null) worker.interrupt();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
