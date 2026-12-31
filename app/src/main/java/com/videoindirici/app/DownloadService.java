package com.videoindirici.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/** İndirmeler sürerken uygulamayı ön planda tutan servis (bildirimli). */
public class DownloadService extends Service {
    private static final String KANAL = "indirmeler";
    private static final int BILDIRIM_ID = 42;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private int bosSayac = 0;

    private final Runnable tik = new Runnable() {
        @Override
        public void run() {
            IndirmeYoneticisi y = IndirmeYoneticisi.ornek(getApplicationContext());
            Object[] ozet = y.aktifOzet();
            if (ozet == null && !y.aktifVar()) {
                bosSayac++;
                if (bosSayac >= 2) {
                    durdur();
                    return;
                }
            } else {
                bosSayac = 0;
            }
            bildirimGuncelle(ozet);
            handler.postDelayed(this, 800);
        }
    };

    public static void baslat(Context c) {
        Intent i = new Intent(c, DownloadService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            c.startForegroundService(i);
        } else {
            c.startService(i);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        kanalOlustur();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification n = bildirim("Hazırlanıyor…", 0, true);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(BILDIRIM_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(BILDIRIM_ID, n);
        }
        handler.removeCallbacks(tik);
        bosSayac = 0;
        handler.post(tik);
        return START_STICKY;
    }

    private void durdur() {
        handler.removeCallbacks(tik);
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(tik);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void kanalOlustur() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel kanal = new NotificationChannel(
                    KANAL, "İndirmeler", NotificationManager.IMPORTANCE_LOW);
            kanal.setDescription("Süren indirmeler");
            kanal.setShowBadge(false);
            nm.createNotificationChannel(kanal);
        }
    }

    private Notification bildirim(String metin, int yuzde, boolean belirsiz) {
        Intent ac = new Intent(this, MainActivity.class);
        ac.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int bayrak = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) bayrak |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 0, ac, bayrak);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, KANAL);
        } else {
            b = new Notification.Builder(this);
        }
        b.setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Video İndirici")
                .setContentText(metin)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        if (belirsiz) {
            b.setProgress(0, 0, true);
        } else {
            b.setProgress(100, Math.max(0, Math.min(100, yuzde)), false);
        }
        return b.build();
    }

    @SuppressWarnings("unchecked")
    private void bildirimGuncelle(Object[] ozet) {
        String metin = "Hazırlanıyor…";
        int yuzde = 0;
        boolean belirsiz = true;
        if (ozet != null && ozet.length >= 3) {
            metin = String.valueOf(ozet[0]);
            yuzde = (Integer) ozet[1];
            belirsiz = (Boolean) ozet[2];
            if (!belirsiz && yuzde > 0) metin = "%" + yuzde + " — " + metin;
        }
        Notification n = bildirim(metin, yuzde, belirsiz);
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        nm.notify(BILDIRIM_ID, n);
    }
}
