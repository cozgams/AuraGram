package org.auragram;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.webkit.WebView;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.ui.LaunchActivity;

import java.util.WeakHashMap;

/**
 * AuraGram Lightweight Background Keep-Alive Service (v17):
 * - Reference-counted Mini App Keep-Alive (safe with multiple Mini App tabs) + Remote AI Control keep-alive.
 * - Android 15/16 (targetSdk 36) compliant: implements onTimeout(int, int) so dataSync FGS never crashes.
 * - Automatically stops itself (0 MB RAM, 0% battery) the instant no Mini App and no Remote AI Control is active.
 */
public class AuraBackgroundService extends Service {

    private static final String CHANNEL_ID = "auragram_bg_keepalive";
    private static final int NOTIF_ID = 9416;
    private static final String ACTION_STOP_ALL = "org.auragram.ACTION_STOP_KEEPALIVE";
    private static final String ACTION_REFRESH = "org.auragram.ACTION_REFRESH_KEEPALIVE";

    private static final Object DEFAULT_OWNER_KEY = new Object();
    private static final WeakHashMap<Object, Boolean> MINI_APP_OWNERS = new WeakHashMap<>();
    private static volatile boolean remoteControlActive = false;
    private static volatile boolean serviceRunning = false;

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    private static volatile boolean foregroundStarted = false;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable wakeRefresher = new Runnable() {
        @Override
        public void run() {
            if (serviceRunning) {
                if (!isMiniAppActive() && !remoteControlActive) {
                    stopSelf();
                    return;
                }
                refreshWakeLock();
                handler.postDelayed(this, 30L * 60L * 1000L);
            }
        }
    };

    public static boolean isServiceRunning() {
        return serviceRunning;
    }

    public static synchronized boolean isMiniAppActive() {
        return !MINI_APP_OWNERS.isEmpty();
    }

    public static synchronized void setMiniAppActive(Context ctx, boolean active) {
        setMiniAppActive(ctx, null, active);
    }

    public static synchronized void setMiniAppActive(Context ctx, Object owner, boolean active) {
        Object key = owner != null ? owner : DEFAULT_OWNER_KEY;
        if (active) {
            if (AuraConfig.miniAppBackgroundKeepAlive) {
                MINI_APP_OWNERS.put(key, Boolean.TRUE);
            }
        } else {
            MINI_APP_OWNERS.remove(key);
        }
        syncServiceState(ctx);
    }

    public static synchronized void clearAllMiniApps(Context ctx) {
        MINI_APP_OWNERS.clear();
        syncServiceState(ctx);
    }

    public static synchronized void setRemoteControlActive(Context ctx, boolean active) {
        remoteControlActive = active;
        syncServiceState(ctx);
    }

    public static synchronized void syncOpenWebViewsKeepAlive(Context ctx) {
        if (AuraConfig.miniAppBackgroundKeepAlive) {
            for (WebView wv : AuraWebAppHelper.snapshotOpenWebViews()) {
                if (wv != null) {
                    MINI_APP_OWNERS.put(wv, Boolean.TRUE);
                }
            }
        }
        syncServiceState(ctx);
    }

    public static synchronized void syncServiceState(Context ctx) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null) return;
        boolean needService = (!MINI_APP_OWNERS.isEmpty() && AuraConfig.miniAppBackgroundKeepAlive) || remoteControlActive;
        try {
            Intent i = new Intent(app, AuraBackgroundService.class);
            if (needService) {
                i.setAction(ACTION_REFRESH);
                if (serviceRunning && foregroundStarted) {
                    app.startService(i);
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(i);
                } else {
                    app.startService(i);
                }
            } else if (serviceRunning && foregroundStarted) {
                app.stopService(i);
            }
        } catch (Throwable ignore) {
            // Gracefully handle Android 12+ ForegroundServiceStartNotAllowedException when started from background
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        serviceRunning = true;
        ensureChannel();
        acquireLocks();
        handler.postDelayed(wakeRefresher, 30L * 60L * 1000L);
    }

    private void promoteToForegroundSafe(Notification notif) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, notif);
        }
        foregroundStarted = true;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP_ALL.equals(intent.getAction())) {
            synchronized (AuraBackgroundService.class) {
                MINI_APP_OWNERS.clear();
                remoteControlActive = false;
            }
            if (AuraRemoteControl.isRunning()) {
                AuraRemoteControl.stop();
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !foregroundStarted) {
                try {
                    promoteToForegroundSafe(buildNotification(false));
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    foregroundStarted = false;
                } catch (Throwable ignore) {
                }
            }
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        boolean miniOn = isMiniAppActive() && AuraConfig.miniAppBackgroundKeepAlive;
        if (!miniOn && !remoteControlActive) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !foregroundStarted) {
                try {
                    promoteToForegroundSafe(buildNotification(false));
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    foregroundStarted = false;
                } catch (Throwable ignore) {
                }
            }
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        refreshWakeLock();
        Notification notif = buildNotification(miniOn);
        try {
            promoteToForegroundSafe(notif);
        } catch (Throwable ignore) {
            if (Build.VERSION.SDK_INT < 34) {
                try {
                    startForeground(NOTIF_ID, notif);
                    foregroundStarted = true;
                } catch (Throwable ignore2) {
                    stopSelf(startId);
                    return START_NOT_STICKY;
                }
            } else {
                stopSelf(startId);
                return START_NOT_STICKY;
            }
        }
        return START_NOT_STICKY;
    }

    /**
     * Required on Android 15/16 (targetSdk 35/36) for dataSync foreground services:
     * cleanly stops service at OS timeout boundary instead of crashing with RemoteServiceException.
     */
    @Override
    public void onTimeout(int startId, int fgsType) {
        synchronized (AuraBackgroundService.class) {
            MINI_APP_OWNERS.clear();
            remoteControlActive = false;
        }
        if (AuraRemoteControl.isRunning()) {
            AuraRemoteControl.stop();
        }
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
            foregroundStarted = false;
        } catch (Throwable ignore) {
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        foregroundStarted = false;
        serviceRunning = false;
        handler.removeCallbacks(wakeRefresher);
        releaseLocks();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID,
                        "AuraGram Background Service",
                        NotificationManager.IMPORTANCE_LOW
                );
                ch.setDescription("Keeps Mini App ad timers and Remote AI Control active while you use other apps.");
                ch.setShowBadge(false);
                ch.enableVibration(false);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private Notification buildNotification(boolean miniOn) {
        String text;
        if (miniOn && remoteControlActive) {
            text = "Mini App Keep-Alive & Remote AI active";
        } else if (miniOn) {
            text = "Mini App running in background (ad timers active)";
        } else {
            text = "Remote AI Control active (Antigravity / OpenCode)";
        }

        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }

        Intent openIntent = new Intent(this, LaunchActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 1, openIntent, piFlags);

        Intent stopIntent = new Intent(this, AuraBackgroundService.class);
        stopIntent.setAction(ACTION_STOP_ALL);
        PendingIntent stopPi = PendingIntent.getService(this, 2, stopIntent, piFlags);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);

        b.setSmallIcon(R.drawable.aura_ic_keepalive)
                .setContentTitle("AuraGram Keep-Alive")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPi)
                .addAction(0, "Stop", stopPi);

        return b.build();
    }

    private void acquireLocks() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AuraGram:KeepAlive");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(45 * 60 * 1000L);
            }
        } catch (Throwable ignore) {
        }
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null && wifiLock == null) {
                int mode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                        ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                        : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                wifiLock = wm.createWifiLock(mode, "AuraGram:WifiKeepAlive");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            }
        } catch (Throwable ignore) {
        }
    }

    private void refreshWakeLock() {
        try {
            if (wakeLock != null) {
                wakeLock.acquire(45 * 60 * 1000L);
            }
        } catch (Throwable ignore) {
        }
    }

    private void releaseLocks() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignore) {
        }
        wakeLock = null;
        try {
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (Throwable ignore) {
        }
        wifiLock = null;
    }
}
