package com.videoindirici.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import com.yausername.ffmpeg.FFmpeg;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import kotlin.Unit;
import kotlin.jvm.functions.Function3;

/** Gömülü yt-dlp + ffmpeg ile indirme işlerini yöneten tekil sınıf. */
public class IndirmeYoneticisi {
    private static final String[] MEDYA_UZANTILARI = {
            ".mp4", ".mkv", ".webm", ".mov", ".avi", ".m4v", ".mp3", ".m4a", ".ogg", ".wav", ".flac"
    };
    private static final Pattern HIZ_RE = Pattern.compile("at\\s+([0-9.]+\\s*[KMGTP]?i?B/s)");
    private static final Pattern HEDEF_RE = Pattern.compile("\\[download] Destination: (.+)$");
    private static final Pattern BIRLESTIR_RE = Pattern.compile("Merging formats into \"(.+)\"");

    private static IndirmeYoneticisi ornek;

    public static synchronized IndirmeYoneticisi ornek(Context c) {
        if (ornek == null) ornek = new IndirmeYoneticisi(c.getApplicationContext());
        return ornek;
    }

    private final Context ctx;
    private final Object kilit = new Object();
    private final List<Job> isler = new ArrayList<>();
    private final LinkedList<String> sira = new LinkedList<>();
    private final Set<String> iptaller = new HashSet<>();
    private final File calismaKok;
    private final SharedPreferences gecmisPref;
    private final Map<String, String> termuxEslesme = new HashMap<>();

    private volatile boolean baslatildi = false;
    private volatile boolean hazir = false;
    private volatile boolean guncelleniyor = false;
    private volatile String baslatmaHatasi = null;
    private volatile String ytdlpSurum = "";

    private IndirmeYoneticisi(Context c) {
        ctx = c;
        calismaKok = new File(ctx.getExternalFilesDir(null), "isler");
        if (!calismaKok.exists()) calismaKok.mkdirs();
        gecmisPref = ctx.getSharedPreferences("gecmis", Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------ başlatma

    public void baslat() {
        synchronized (kilit) {
            if (baslatildi) return;
            baslatildi = true;
        }
        Thread isci = new Thread(this::isciDongusu, "indirme-isci");
        isci.setDaemon(true);
        isci.start();

        Thread kurulum = new Thread(() -> {
            try {
                YoutubeDL.getInstance().init(ctx);
                try {
                    FFmpeg.getInstance().init(ctx);
                } catch (Throwable t) {
                    // ffmpeg olmadan da temel indirme çalışır
                }
                String v = "";
                try {
                    v = YoutubeDL.getInstance().versionName(ctx);
                } catch (Throwable ignored) {
                }
                synchronized (kilit) {
                    ytdlpSurum = v == null ? "" : v;
                    hazir = true;
                    kilit.notifyAll();
                }
            } catch (Throwable t) {
                synchronized (kilit) {
                    baslatmaHatasi = t.getMessage() == null ? t.toString() : t.getMessage();
                    kilit.notifyAll();
                }
            }
        }, "ytdlp-kurulum");
        kurulum.setDaemon(true);
        kurulum.start();
    }

    // ------------------------------------------------------------------ köprü API'si

    public String healthJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("ready", hazir);
            o.put("ytdlp", true);
            o.put("ffmpeg", true);
            o.put("version", "2.0.0");
            o.put("downloadDir", "İndirilenler/VideoIndirici");
            o.put("ytdlpVersion", ytdlpSurum == null ? "" : ytdlpSurum);
            o.put("updating", guncelleniyor);
            o.put("cerez", cerezVarMi());
            o.put("error", baslatmaHatasi);
            return o.toString();
        } catch (JSONException e) {
            return "{\"ok\":false,\"error\":\"json\"}";
        }
    }

    public String downloadJson(String govde) {
        try {
            JSONObject v = new JSONObject(govde == null ? "{}" : govde);
            String url = v.optString("url", "").trim();
            if (url.isEmpty()) return hataJson("Link boş.");
            if (!url.matches("(?i)^https?://.+")) return hataJson("Geçerli bir http(s) linki gir.");
            String mod = "audio".equals(v.optString("mode")) ? "audio" : "video";
            String kalite = v.optString("quality", "1080");
            if (!kalite.equals("1080") && !kalite.equals("720") && !kalite.equals("480")
                    && !kalite.equals("360") && !kalite.equals("en")) {
                kalite = "1080";
            }
            Job j = new Job();
            j.id = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
            j.url = url;
            j.mode = mod;
            j.quality = kalite;
            j.subtitles = v.optBoolean("subtitles", false);
            j.playlist = v.optBoolean("playlist", false);
            j.status = "queued";
            j.created = System.currentTimeMillis();
            synchronized (kilit) {
                isler.add(j);
                if (isler.size() > 60) {
                    for (int i = 0; i < isler.size() - 60; i++) {
                        Job eski = isler.get(i);
                        if (!eski.aktif()) isler.remove(i--);
                    }
                }
                sira.add(j.id);
                kilit.notifyAll();
            }
            DownloadService.baslat(ctx);
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("job", j.toJson());
            return o.toString();
        } catch (Exception e) {
            return hataJson("İstek okunamadı: " + e.getMessage());
        }
    }

    public String jobsJson() {
        try {
            JSONArray dizi = new JSONArray();
            synchronized (kilit) {
                for (Job j : isler) dizi.put(j.toJson());
            }
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("jobs", dizi);
            return o.toString();
        } catch (JSONException e) {
            return "{\"ok\":false,\"error\":\"json\"}";
        }
    }

    public String cancelJson(String id) {
        Job j = null;
        boolean calisiyor = false;
        synchronized (kilit) {
            iptaller.add(id);
            for (Job x : isler) {
                if (x.id.equals(id)) {
                    j = x;
                    break;
                }
            }
            if (j != null && "queued".equals(j.status)) {
                j.status = "canceled";
            } else if (j != null && j.aktif()) {
                calisiyor = true;
            }
        }
        if (calisiyor) {
            try {
                YoutubeDL.getInstance().destroyProcessById(id);
            } catch (Throwable ignored) {
            }
        }
        String tid;
        synchronized (kilit) {
            tid = termuxEslesme.get(id);
        }
        if (tid != null) {
            final String ftid = tid;
            new Thread(() -> {
                try {
                    httpPostJson("http://127.0.0.1:8765/api/cancel",
                            new JSONObject().put("id", ftid).toString(), 1500);
                } catch (Throwable ignored) {
                }
            }, "termux-iptal").start();
        }
        return "{\"ok\":true}";
    }

    // ------------------------------------------------------------------ Termux yedeği (403 için güncel Python)

    private static final String TERMUX_URL = "http://127.0.0.1:8765";
    private static final String SERVER_DOSYA_ADI = "video_indirici_server.py";
    private static final String SERVER_YOLU = "/storage/emulated/0/Download/" + SERVER_DOSYA_ADI;

    public String termuxIndirJson(final String jobId) {
        final Job j = isBul(jobId);
        if (j == null) return hataJson("İş bulunamadı.");
        synchronized (kilit) {
            iptaller.remove(jobId);
            j.status = "queued";
            j.progress = 0;
            j.error = null;
            j.speed = null;
            j.eta = null;
        }
        new Thread(() -> termuxAkis(jobId), "termux-akis-" + jobId).start();
        return "{\"ok\":true}";
    }

    private void termuxAkis(String jobId) {
        Job job = isBul(jobId);
        if (job == null) return;
        try {
            JSONObject health = null;
            try {
                health = httpGetJson(TERMUX_URL + "/api/health", 900);
            } catch (Throwable ignored) {
            }
            if (health == null || !health.optBoolean("ok")) {
                serverDosyasiYaz();
                termuxBaslat();
                boolean ayakta = false;
                for (int i = 0; i < 24; i++) {
                    Thread.sleep(500);
                    try {
                        health = httpGetJson(TERMUX_URL + "/api/health", 800);
                        if (health != null && health.optBoolean("ok")) {
                            ayakta = true;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (!ayakta) {
                    throw new IOException("Termux sunucusu başlatılamadı. Termux kurulu mu ve "
                            + "~/.termux/termux.properties içinde allow-external-apps=true mı?");
                }
            }
            synchronized (kilit) {
                if (iptaller.contains(jobId)) {
                    job.status = "canceled";
                    return;
                }
                job.status = "downloading";
            }
            JSONObject govde = new JSONObject();
            govde.put("url", job.url);
            govde.put("mode", job.mode);
            govde.put("quality", job.quality);
            govde.put("subtitles", job.subtitles);
            govde.put("playlist", job.playlist);
            JSONObject yanit = httpPostJson(TERMUX_URL + "/api/download", govde.toString(), 8000);
            if (yanit == null || !yanit.optBoolean("ok")) {
                throw new IOException(yanit != null ? yanit.optString("error", "Termux isteği reddedildi.")
                        : "Termux sunucusuna bağlanılamadı.");
            }
            String tid = yanit.getJSONObject("job").getString("id");
            synchronized (kilit) {
                termuxEslesme.put(jobId, tid);
            }
            while (true) {
                Thread.sleep(700);
                JSONObject jr;
                try {
                    jr = httpGetJson(TERMUX_URL + "/api/jobs", 1500);
                } catch (Throwable e) {
                    continue;
                }
                if (jr == null) continue;
                JSONArray dizi = jr.optJSONArray("jobs");
                if (dizi == null) continue;
                JSONObject tj = null;
                for (int i = 0; i < dizi.length(); i++) {
                    JSONObject x = dizi.optJSONObject(i);
                    if (x != null && tid.equals(x.optString("id"))) {
                        tj = x;
                        break;
                    }
                }
                if (tj == null) continue;
                String durum = tj.optString("status", "downloading");
                synchronized (kilit) {
                    if (tj.has("progress") && !tj.isNull("progress")) {
                        job.progress = tj.optDouble("progress", job.progress);
                    }
                    job.speed = tj.isNull("speed") ? null : tj.optString("speed", null);
                    job.eta = tj.isNull("eta") ? null : tj.optString("eta", null);
                    String baslik = tj.isNull("title") ? null : tj.optString("title", null);
                    if (baslik != null && !baslik.isEmpty()) job.title = baslik;
                    if ("done".equals(durum)) {
                        job.progress = 100;
                        String fn = tj.isNull("filename") ? null : tj.optString("filename", null);
                        if (fn != null && !fn.isEmpty()) {
                            job.filename = fn;
                            job.file = "İndirilenler/VideoIndirici/" + fn;
                        }
                        job.error = null;
                    } else if ("error".equals(durum)) {
                        job.error = tj.isNull("error") ? "Termux indirme hatası" : tj.optString("error", "");
                    }
                    job.status = durum;
                    if ("done".equals(durum) || "error".equals(durum) || "canceled".equals(durum)) {
                        job.speed = null;
                        job.eta = null;
                        termuxEslesme.remove(jobId);
                        iptaller.remove(jobId);
                    }
                }
                if ("done".equals(durum)) {
                    if (job.filename != null) gecmiseEkle(job.filename, 0, "");
                    return;
                }
                if ("error".equals(durum) || "canceled".equals(durum)) return;
            }
        } catch (Throwable t) {
            String mesaj = t.getMessage() == null ? t.toString() : t.getMessage();
            if (mesaj.length() > 400) mesaj = mesaj.substring(0, 400);
            synchronized (kilit) {
                job.status = "error";
                job.error = "Termux: " + mesaj;
                job.speed = null;
                job.eta = null;
                termuxEslesme.remove(jobId);
                iptaller.remove(jobId);
            }
        }
    }

    private void serverDosyasiYaz() throws IOException {
        byte[] veri = new byte[0];
        try (InputStream in = ctx.getAssets().open("termux_server.py")) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bos.write(b, 0, n);
            veri = bos.toByteArray();
        } catch (IOException e) {
            throw new IOException("Sunucu betiği okunamadı.");
        }
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = ctx.getContentResolver();
            try {
                cr.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                        new String[]{SERVER_DOSYA_ADI});
            } catch (Throwable ignored) {
            }
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, SERVER_DOSYA_ADI);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "text/x-python");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new IOException("Sunucu betiği yazılamadı.");
            try (OutputStream out = cr.openOutputStream(uri)) {
                if (out == null) throw new IOException("Sunucu betiği yazılamadı.");
                out.write(veri);
                out.flush();
            }
            ContentValues bitir = new ContentValues();
            bitir.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(uri, bitir, null, null);
        } else {
            File hedef = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), SERVER_DOSYA_ADI);
            try (FileOutputStream fos = new FileOutputStream(hedef)) {
                fos.write(veri);
            }
        }
    }

    private void termuxBaslat() throws IOException {
        try {
            if (ctx.checkSelfPermission("com.termux.permission.RUN_COMMAND")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                throw new SecurityException("izin yok");
            }
        } catch (SecurityException se) {
            throw new IOException("Termux komut izni verilmemiş. Telefon Ayarları > Uygulamalar > Video İndirici > İzinler bölümünden Termux komut çalıştırma iznini aç.");
        }
        try {
            String komut = "export PATH=/data/data/com.termux/files/usr/bin:$PATH; "
                    + "nohup python3 \"" + SERVER_YOLU + "\" --port 8765 --cikti "
                    + "\"/storage/emulated/0/Download/VideoIndirici\" "
                    + ">/data/data/com.termux/files/home/vi_server.log 2>&1 &";
            final Intent i = new Intent("com.termux.RUN_COMMAND");
            i.setClassName("com.termux", "com.termux.app.RunCommandService");
            i.putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash");
            i.putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{"-c", komut});
            i.putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home");
            i.putExtra("com.termux.RUN_COMMAND_BACKGROUND", true);
            i.putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0");
            final Throwable[] hata = new Throwable[1];
            final java.util.concurrent.CountDownLatch kapi = new java.util.concurrent.CountDownLatch(1);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    ctx.startService(i);
                } catch (Throwable t) {
                    hata[0] = t;
                } finally {
                    kapi.countDown();
                }
            });
            kapi.await(4, java.util.concurrent.TimeUnit.SECONDS);
            if (hata[0] != null) throw hata[0];
        } catch (SecurityException se) {
            throw new IOException("Termux komut izni reddedildi. Ayarlar > Uygulamalar > Video İndirici > İzinler'den Termux iznini aç.");
        } catch (Throwable t) {
            String ayrinti = t.getMessage() == null ? "" : (": " + t.getMessage());
            throw new IOException("Termux başlatılamadı (" + t.getClass().getSimpleName() + ayrinti
                    + "). Termux kurulu ve allow-external-apps=true mi? Termux'u tamamen kapatıp yeniden aç.");
        }
    }

    private static String httpOku(HttpURLConnection c) throws IOException {
        int kod = c.getResponseCode();
        InputStream is = kod >= 400 ? c.getErrorStream() : c.getInputStream();
        if (is == null) return null;
        try (InputStream in = is) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) bos.write(b, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static JSONObject httpGetJson(String url, int zamanAsimiMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(zamanAsimiMs);
        c.setReadTimeout(zamanAsimiMs);
        c.setRequestMethod("GET");
        try {
            String s = httpOku(c);
            return s == null ? null : new JSONObject(s);
        } catch (JSONException e) {
            throw new IOException("geçersiz yanıt");
        } finally {
            c.disconnect();
        }
    }

    private static JSONObject httpPostJson(String url, String govde, int zamanAsimiMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(zamanAsimiMs);
        c.setReadTimeout(zamanAsimiMs);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        try {
            try (OutputStream os = c.getOutputStream()) {
                os.write(govde.getBytes(StandardCharsets.UTF_8));
            }
            String s = httpOku(c);
            return s == null ? null : new JSONObject(s);
        } catch (JSONException e) {
            throw new IOException("geçersiz yanıt");
        } finally {
            c.disconnect();
        }
    }

    public String historyJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("files", gecmisOku());
            return o.toString();
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"json\"}";
        }
    }

    public String updateJson() {
        if (!hazir) return hataJson("Uygulama henüz hazır değil.");
        synchronized (kilit) {
            if (guncelleniyor) return hataJson("Güncelleme zaten sürüyor.");
            guncelleniyor = true;
        }
        Thread t = new Thread(() -> {
            try {
                YoutubeDL.getInstance().updateYoutubeDL(ctx, YoutubeDL.UpdateChannel._STABLE);
                String v = YoutubeDL.getInstance().versionName(ctx);
                synchronized (kilit) {
                    ytdlpSurum = v == null ? "" : v;
                }
            } catch (Throwable ignored) {
            } finally {
                guncelleniyor = false;
            }
        }, "ytdlp-guncelle");
        t.setDaemon(true);
        t.start();
        return "{\"ok\":true}";
    }

    public File cerezDosyasi() {
        return new File(ctx.getFilesDir(), "cookies.txt");
    }

    public boolean cerezVarMi() {
        File f = cerezDosyasi();
        return f.exists() && f.length() > 0;
    }

    /** WebView'den alınan çerezleri ve tam User-Agent'ı kaydeder. */
    public void cerezKaydet(String cerezIcerigi, String ua) {
        try {
            try (FileOutputStream fos = new FileOutputStream(cerezDosyasi())) {
                fos.write(cerezIcerigi.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
        ctx.getSharedPreferences("ayarlar", Context.MODE_PRIVATE).edit()
                .putString("ozel_ua", ua == null ? "" : ua)
                .apply();
    }

    public void cerezTemizle() {
        try {
            File f = cerezDosyasi();
            if (f.exists()) f.delete();
        } catch (Throwable ignored) {
        }
        ctx.getSharedPreferences("ayarlar", Context.MODE_PRIVATE).edit()
                .remove("ozel_ua")
                .apply();
    }

    public Job isBul(String id) {
        if (id == null) return null;
        synchronized (kilit) {
            for (Job j : isler) if (j.id.equals(id)) return j;
        }
        return null;
    }

    /** Aynı işi (aynı id ile) 403 sonrası doğrulama çerezleriyle yeniden sıraya koyar. */
    public String tekrarDene(String eskiId) {
        try {
            synchronized (kilit) {
                Job j = null;
                for (Job x : isler) {
                    if (x.id.equals(eskiId)) {
                        j = x;
                        break;
                    }
                }
                if (j == null) return hataJson("İş bulunamadı.");
                iptaller.remove(j.id);
                j.status = "queued";
                j.progress = 0;
                j.speed = null;
                j.eta = null;
                j.error = null;
                j.title = null;
                j.file = null;
                j.filename = null;
                j.created = System.currentTimeMillis();
                sira.add(j.id);
                kilit.notifyAll();
                JSONObject o = new JSONObject();
                o.put("ok", true);
                o.put("job", j.toJson());
                String sonuc = o.toString();
                DownloadService.baslat(ctx);
                return sonuc;
            }
        } catch (Exception e) {
            return hataJson("İndirme tekrar başlatılamadı.");
        }
    }

    private static String hataJson(String mesaj) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", mesaj);
            return o.toString();
        } catch (JSONException e) {
            return "{\"ok\":false,\"error\":\"hata\"}";
        }
    }

    // ------------------------------------------------------------------ servis yardımcıları

    public boolean aktifVar() {
        synchronized (kilit) {
            for (Job j : isler) {
                if (j.aktif() || "queued".equals(j.status)) return true;
            }
            return false;
        }
    }

    /** Bildirim için kısa özet: [başlık, yüzde, belirsiz] */
    public Object[] aktifOzet() {
        synchronized (kilit) {
            if (!hazir && baslatmaHatasi == null) {
                return new Object[]{"Hazırlanıyor…", 0, true};
            }
            int bekleyen = 0;
            Job calisan = null;
            for (Job j : isler) {
                if ("queued".equals(j.status)) bekleyen++;
                else if (j.aktif()) calisan = j;
            }
            if (calisan != null) {
                String ad = calisan.title != null && !calisan.title.isEmpty()
                        ? calisan.title : calisan.url;
                if (ad.length() > 60) ad = ad.substring(0, 57) + "…";
                int yuzde = (int) Math.round(calisan.progress);
                return new Object[]{ad, yuzde, !"downloading".equals(calisan.status) && yuzde == 0};
            }
            if (bekleyen > 0) return new Object[]{"Sırada " + bekleyen + " indirme var", 0, true};
            return null;
        }
    }

    // ------------------------------------------------------------------ işçi

    private void isciDongusu() {
        while (true) {
            String id;
            synchronized (kilit) {
                while (sira.isEmpty()) {
                    try {
                        kilit.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                id = sira.poll();
            }
            try {
                isiCalistir(id);
            } catch (Throwable ignored) {
            }
        }
    }

    private Job bul(String id) {
        synchronized (kilit) {
            for (Job j : isler) if (j.id.equals(id)) return j;
        }
        return null;
    }

    private void isiCalistir(String id) {
        Job job = bul(id);
        if (job == null) return;
        synchronized (kilit) {
            if (iptaller.contains(id)) {
                job.status = "canceled";
                iptaller.remove(id);
                return;
            }
        }

        // kurulumun bitmesini bekle
        while (true) {
            synchronized (kilit) {
                if (hazir) break;
                if (baslatmaHatasi != null) {
                    job.status = "error";
                    job.error = "Başlatma hatası: " + baslatmaHatasi;
                    iptaller.remove(id);
                    return;
                }
                try {
                    kilit.wait(300);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }

        File isKlasoru = new File(calismaKok, id);
        isKlasoru.mkdirs();
        synchronized (kilit) {
            job.status = "downloading";
            job.progress = 0;
            job.error = null;
        }

        try {
            YoutubeDLRequest istek = istekOlustur(job, isKlasoru);
            Function3<Float, Long, String, Unit> geriBildirim = new Function3<Float, Long, String, Unit>() {
                @Override
                public Unit invoke(Float progress, Long etaSn, String satir) {
                synchronized (kilit) {
                    if (iptaller.contains(id)) return Unit.INSTANCE;
                    if (satir != null) {
                        Matcher mh = HIZ_RE.matcher(satir);
                        if (mh.find()) job.speed = mh.group(1).replaceAll("\\s+", " ");
                        Matcher mhd = HEDEF_RE.matcher(satir);
                        if (mhd.find()) {
                            String ad = new File(mhd.group(1).trim()).getName();
                            job.title = ad;
                        }
                        Matcher mb = BIRLESTIR_RE.matcher(satir);
                        if (mb.find()) {
                            String ad = new File(mb.group(1).trim()).getName();
                            job.title = ad;
                        }
                        if (satir.contains("100%")) {
                            job.progress = 100;
                            job.status = "processing";
                        }
                    }
                    if (progress != null && progress >= 0) {
                        if (progress > job.progress) job.progress = Math.min(100, progress);
                        if (job.progress >= 100 || "processing".equals(job.status)) {
                            job.status = "processing";
                        }
                    }
                    if (etaSn != null && etaSn >= 0) {
                        job.eta = String.format(Locale.US, "%02d:%02d", etaSn / 60, etaSn % 60);
                    } else {
                        job.eta = null;
                    }
                }
                return Unit.INSTANCE;
                }
            };
            int deneme = 0;
            while (true) {
                try {
                    YoutubeDL.getInstance().execute(istek, id, geriBildirim);
                    break;
                } catch (Throwable e) {
                    String em = String.valueOf(e.getMessage());
                    // Site ara sıra JS doğrulama sayfası döndürüp PhantomJS isteyebiliyor;
                    // aynı isteği birkaç kez tazelemek genelde doğrudan sayfayı getirir.
                    boolean jsDogrulama = em.contains("PhantomJS not found");
                    if (jsDogrulama && deneme < 2 && !(e instanceof YoutubeDL.CanceledException)) {
                        synchronized (kilit) {
                            if (iptaller.contains(id)) throw e;
                            job.status = "downloading";
                            job.progress = 0;
                            job.speed = null;
                            job.eta = null;
                        }
                        deneme++;
                        Thread.sleep(1200L * deneme);
                        istek = istekOlustur(job, isKlasoru);
                        continue;
                    }
                    throw e;
                }
            }

            // iptal edildiyse
            synchronized (kilit) {
                if (iptaller.contains(id) || "canceled".equals(job.status)) {
                    job.status = "canceled";
                    job.speed = null;
                    job.eta = null;
                    iptaller.remove(id);
                    sil(isKlasoru);
                    return;
                }
                job.status = "processing";
                job.progress = 100;
                job.speed = null;
                job.eta = null;
            }

            File medya = enBuyukMedya(isKlasoru);
            if (medya == null) {
                throw new IOException("İndirme tamamlandı ama medya dosyası bulunamadı.");
            }
            String[] sonuc = kopyalaIndirilenlere(medya);
            String ad = sonuc[0];
            String uri = sonuc[1];
            long boyut = medya.length();
            sil(isKlasoru);

            synchronized (kilit) {
                job.status = "done";
                job.progress = 100;
                job.filename = ad;
                job.file = "İndirilenler/VideoIndirici/" + ad;
                if (job.title == null || job.title.isEmpty() || job.title.equals(ad)) {
                    job.title = ad;
                }
                job.speed = null;
                job.eta = null;
                iptaller.remove(id);
            }
            gecmiseEkle(ad, boyut, uri);
        } catch (YoutubeDL.CanceledException e) {
            synchronized (kilit) {
                job.status = "canceled";
                job.speed = null;
                job.eta = null;
                iptaller.remove(id);
            }
            sil(isKlasoru);
        } catch (Throwable e) {
            synchronized (kilit) {
                if (iptaller.contains(id)) {
                    job.status = "canceled";
                } else {
                    job.status = "error";
                    job.error = hataMesaji(e);
                }
                job.speed = null;
                job.eta = null;
                iptaller.remove(id);
            }
            sil(isKlasoru);
        }
    }

    private YoutubeDLRequest istekOlustur(Job job, File klasor) {
        YoutubeDLRequest istek = new YoutubeDLRequest(job.url);
        istek.addOption("--no-warnings");
        istek.addOption("--ignore-config");
        istek.addOption("--no-mtime");
        istek.addOption("--retries", "5");
        istek.addOption("--fragment-retries", "5");
        // Kayıtlı özel UA yalnızca WebView'den çerez alındığında kullanılır; aksi halde
        // yt-dlp'nin varsayılan masaüstü Chrome UA'sı kalır (mobil UA bazı sitelerde JS
        // doğrulama sayfası tetikliyor; o da PhantomJS istiyor).
        if (cerezVarMi()) {
            String ua = ctx.getSharedPreferences("ayarlar", Context.MODE_PRIVATE).getString("ozel_ua", "");
            if (ua != null && !ua.trim().isEmpty()) {
                istek.addOption("--user-agent", ua.trim());
            }
        }
        try {
            android.net.Uri u = android.net.Uri.parse(job.url);
            if (u.getScheme() != null && u.getHost() != null) {
                istek.addOption("--add-header", "Referer:" + u.getScheme() + "://" + u.getHost() + "/");
            }
        } catch (Throwable ignored) {
        }
        if (cerezVarMi()) {
            istek.addOption("--cookies", cerezDosyasi().getAbsolutePath());
        }
        if (job.playlist) {
            istek.addOption("--yes-playlist");
        } else {
            istek.addOption("--no-playlist");
        }
        istek.addOption("-o", new File(klasor, "%(title).180B [%(id)s].%(ext)s").getAbsolutePath());

        if ("audio".equals(job.mode)) {
            istek.addOption("-f", "ba/b");
            istek.addOption("-x");
            istek.addOption("--audio-format", "mp3");
            istek.addOption("--audio-quality", "0");
        } else {
            String q = job.quality;
            String fmt;
            if ("en".equals(q)) {
                fmt = "bv*[ext=mp4]+ba[ext=m4a]/bv*+ba/b";
            } else {
                fmt = "bv*[height<=" + q + "][ext=mp4]+ba[ext=m4a]/"
                        + "bv*[height<=" + q + "]+ba/b[height<=" + q + "]/b";
            }
            istek.addOption("-f", fmt);
            istek.addOption("--merge-output-format", "mp4/mkv");
        }
        if (job.subtitles) {
            istek.addOption("--write-subs");
            istek.addOption("--write-auto-subs");
            istek.addOption("--sub-langs", "tr,en");
        }
        return istek;
    }

    private static String hataMesaji(Throwable e) {
        String m = e.getMessage();
        if (m == null || m.trim().isEmpty()) m = e.toString();
        m = m.replace("ERROR:", "").trim();
        // genelde son satır en açıklayıcıdır
        String[] satirlar = m.split("\\r?\\n");
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, satirlar.length - 3); i < satirlar.length; i++) {
            String s = satirlar[i].trim();
            if (s.isEmpty()) continue;
            if (sb.length() > 0) sb.append(" ");
            sb.append(s);
        }
        if (sb.length() == 0) sb.append(m);
        if (sb.length() > 400) sb.setLength(400);
        return sb.toString();
    }

    // ------------------------------------------------------------------ dosyalar

    private static boolean medyaMi(String ad) {
        String k = ad.toLowerCase(Locale.US);
        for (String u : MEDYA_UZANTILARI) if (k.endsWith(u)) return true;
        return false;
    }

    private static File enBuyukMedya(File klasor) {
        File enIyi = null;
        long enBuyuk = -1;
        File[] dosyalar = klasor.listFiles();
        if (dosyalar == null) return null;
        for (File f : dosyalar) {
            if (!f.isFile()) continue;
            String ad = f.getName();
            if (ad.endsWith(".part") || ad.endsWith(".ytdl") || ad.startsWith(".")) continue;
            if (!medyaMi(ad)) continue;
            if (f.length() > enBuyuk) {
                enBuyuk = f.length();
                enIyi = f;
            }
        }
        return enIyi;
    }

    private static void sil(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] cocuklar = f.listFiles();
            if (cocuklar != null) for (File c : cocuklar) sil(c);
        }
        f.delete();
    }

    private static String mime(String ad) {
        String k = ad.toLowerCase(Locale.US);
        if (k.endsWith(".mp4") || k.endsWith(".m4v")) return "video/mp4";
        if (k.endsWith(".mkv")) return "video/x-matroska";
        if (k.endsWith(".webm")) return "video/webm";
        if (k.endsWith(".mov")) return "video/quicktime";
        if (k.endsWith(".avi")) return "video/x-msvideo";
        if (k.endsWith(".mp3")) return "audio/mpeg";
        if (k.endsWith(".m4a")) return "audio/mp4";
        if (k.endsWith(".ogg")) return "audio/ogg";
        if (k.endsWith(".wav")) return "audio/wav";
        if (k.endsWith(".flac")) return "audio/flac";
        return "application/octet-stream";
    }

    /** Dosyayı İndirilenler/VideoIndirici'ye kopyalar; [görünenAd, uri] döner. */
    private String[] kopyalaIndirilenlere(File kaynak) throws IOException {
        String ad = kaynak.getName();
        String mimeTur = mime(ad);
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = ctx.getContentResolver();
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, ad);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mimeTur);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/VideoIndirici");
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new IOException("İndirilenler klasörüne kayıt açılamadı.");
            try (InputStream in = new FileInputStream(kaynak);
                 OutputStream out = cr.openOutputStream(uri)) {
                if (out == null) throw new IOException("Çıktı akışı açılamadı.");
                kopyala(in, out);
            } catch (IOException e) {
                try {
                    cr.delete(uri, null, null);
                } catch (Throwable ignored) {
                }
                throw e;
            }
            ContentValues bitir = new ContentValues();
            bitir.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(uri, bitir, null, null);
            return new String[]{ad, uri.toString()};
        }

        // Android 9 ve altı
        File hedefKlasor = new File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "VideoIndirici");
        if (!hedefKlasor.exists() && !hedefKlasor.mkdirs()) {
            hedefKlasor = new File(ctx.getExternalFilesDir(null), "İndirilenler");
            if (!hedefKlasor.exists()) hedefKlasor.mkdirs();
        }
        File hedef = new File(hedefKlasor, ad);
        if (hedef.exists()) {
            String kok = ad;
            String uzanti = "";
            int nokta = ad.lastIndexOf('.');
            if (nokta > 0) {
                kok = ad.substring(0, nokta);
                uzanti = ad.substring(nokta);
            }
            hedef = new File(hedefKlasor, kok + "_" + (System.currentTimeMillis() / 1000) + uzanti);
        }
        try (InputStream in = new FileInputStream(kaynak);
             OutputStream out = new FileOutputStream(hedef)) {
            kopyala(in, out);
        }
        try {
            MediaScannerConnection.scanFile(ctx, new String[]{hedef.getAbsolutePath()}, new String[]{mimeTur}, null);
        } catch (Throwable ignored) {
        }
        return new String[]{hedef.getName(), Uri.fromFile(hedef).toString()};
    }

    private static void kopyala(InputStream in, OutputStream out) throws IOException {
        byte[] tampon = new byte[128 * 1024];
        int n;
        while ((n = in.read(tampon)) > 0) out.write(tampon, 0, n);
        out.flush();
    }

    // ------------------------------------------------------------------ geçmiş

    private JSONArray gecmisOku() {
        String s = gecmisPref.getString("files", "[]");
        try {
            return new JSONArray(s);
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    private synchronized void gecmiseEkle(String ad, long boyut, String uri) {
        try {
            JSONArray eski = gecmisOku();
            JSONArray yeni = new JSONArray();
            JSONObject kayit = new JSONObject();
            kayit.put("name", ad);
            kayit.put("size", boyut);
            kayit.put("mtime", System.currentTimeMillis() / 1000);
            kayit.put("uri", uri);
            yeni.put(kayit);
            for (int i = 0; i < eski.length() && yeni.length() < 100; i++) {
                JSONObject e = eski.optJSONObject(i);
                if (e != null) yeni.put(e);
            }
            gecmisPref.edit().putString("files", yeni.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ Job

    public static class Job {
        String id, url, mode, quality, title, status, speed, eta, file, filename, error;
        boolean subtitles, playlist;
        double progress;
        long created;

        boolean aktif() {
            return "downloading".equals(status) || "processing".equals(status);
        }

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("url", url);
            o.put("mode", mode);
            o.put("quality", quality);
            o.put("subtitles", subtitles);
            o.put("playlist", playlist);
            o.put("title", title == null ? JSONObject.NULL : title);
            o.put("status", status);
            o.put("progress", Math.round(progress * 10.0) / 10.0);
            o.put("speed", speed == null ? JSONObject.NULL : speed);
            o.put("eta", eta == null ? JSONObject.NULL : eta);
            o.put("file", file == null ? JSONObject.NULL : file);
            o.put("filename", filename == null ? JSONObject.NULL : filename);
            o.put("error", error == null ? JSONObject.NULL : error);
            o.put("created", created);
            return o;
        }
    }
}
