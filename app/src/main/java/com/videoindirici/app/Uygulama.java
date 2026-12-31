package com.videoindirici.app;

import android.app.Application;

public class Uygulama extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        // Gömülü Python + yt-dlp + ffmpeg arka planda hazırlanır
        IndirmeYoneticisi.ornek(this).baslat();
    }
}
