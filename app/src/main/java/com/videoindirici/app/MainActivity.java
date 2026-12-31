package com.videoindirici.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Arayüzü cihaz içi varlıklardan yükler ve native indirme köprüsünü (window.Android) sağlar. */
public class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private static final String BASE = "https://" + HOST + "/";

    private WebView webView;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(Color.rgb(7, 10, 18));
            getWindow().setNavigationBarColor(Color.rgb(7, 10, 18));
        }

        izinIste();

        webView = new WebView(this);
        webView.setBackgroundColor(Color.rgb(7, 10, 18));
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        if (Build.VERSION.SDK_INT >= 26) {
            s.setSafeBrowsingEnabled(false);
        }

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return serve(request.getUrl().toString());
            }

            @Override
            @SuppressWarnings("deprecation")
            public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                return serve(url);
            }
        });
        webView.addJavascriptInterface(new Kopru(), "Android");

        setContentView(webView);
        webView.loadUrl(BASE + "index.html");
    }

    private void izinIste() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
        }
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 102);
        }
        try {
            if (checkSelfPermission("com.termux.permission.RUN_COMMAND") != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"com.termux.permission.RUN_COMMAND"}, 103);
            }
        } catch (Throwable ignored) {
        }
    }

    /** WebView'e enjekte edilen native köprü. Tüm metotlar JSON string döndürür. */
    private class Kopru {
        private final IndirmeYoneticisi y = IndirmeYoneticisi.ornek(MainActivity.this);

        @JavascriptInterface
        public String health() {
            return y.healthJson();
        }

        @JavascriptInterface
        public String download(String json) {
            return y.downloadJson(json);
        }

        @JavascriptInterface
        public String jobs() {
            return y.jobsJson();
        }

        @JavascriptInterface
        public String cancel(String id) {
            return y.cancelJson(id);
        }

        @JavascriptInterface
        public String history() {
            return y.historyJson();
        }

        @JavascriptInterface
        public String update() {
            return y.updateJson();
        }

        @JavascriptInterface
        public void openFile(final String uriStr) {
            runOnUiThread(() -> dosyaAc(uriStr));
        }

        @JavascriptInterface
        public void cerezSec() {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    startActivityForResult(i, 200);
                } catch (Throwable t) {
                    Toast.makeText(MainActivity.this, "Dosya seçici açılamadı.", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public String cerezSil() {
            y.cerezTemizle();
            return "{\"ok\":true}";
        }

        @JavascriptInterface
        public String termuxIndir(String jobId) {
            return y.termuxIndirJson(jobId);
        }

        @JavascriptInterface
        public void siteyiAc(String jobId) {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(MainActivity.this, TarayiciActivity.class);
                    i.putExtra("jobId", jobId);
                    startActivity(i);
                } catch (Throwable t) {
                    Toast.makeText(MainActivity.this, "Tarayıcı açılamadı.", Toast.LENGTH_SHORT).show();
                }
            });
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != 200 || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        File hedef = IndirmeYoneticisi.ornek(this).cerezDosyasi();
        File tmp = new File(hedef.getParentFile(), "cookies.tmp");
        try (InputStream in = getContentResolver().openInputStream(data.getData());
             OutputStream out = new FileOutputStream(tmp)) {
            if (in == null) throw new IOException("okunamadı");
            byte[] b = new byte[8192];
            int n;
            long toplam = 0;
            while ((n = in.read(b)) > 0) {
                out.write(b, 0, n);
                toplam += n;
                if (toplam > 2 * 1024 * 1024) throw new IOException("çok büyük");
            }
            out.flush();
            if (toplam == 0) throw new IOException("boş");
            if (hedef.exists()) hedef.delete();
            if (!tmp.renameTo(hedef)) throw new IOException("kaydedilemedi");
            Toast.makeText(this, "Çerez dosyası kaydedildi.", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            try {
                if (tmp.exists()) tmp.delete();
            } catch (Throwable ignored) {
            }
            Toast.makeText(this, "Çerez dosyası okunamadı.", Toast.LENGTH_SHORT).show();
        }
    }

    private void dosyaAc(String uriStr) {
        try {
            Uri uri = Uri.parse(uriStr);
            String tur = uriStr.startsWith("file:")
                    ? "video/*" : getContentResolver().getType(uri);
            if (tur == null) tur = "*/*";
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, tur);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "Dosyayı açacak uygulama bulunamadı.", Toast.LENGTH_SHORT).show();
        }
    }

    private WebResourceResponse serve(String url) {
        if (url == null || !url.startsWith(BASE)) return null;
        String path = url.substring(BASE.length());
        int cut = path.indexOf('?');
        if (cut < 0) cut = path.indexOf('#');
        if (cut >= 0) path = path.substring(0, cut);
        if (path.isEmpty()) path = "index.html";
        if (path.contains("..") || path.startsWith("/")) return null;

        try {
            InputStream in = getAssets().open("web/" + path, AssetManager.ACCESS_STREAMING);
            String mime = mimeOf(path);
            Map<String, String> headers = new HashMap<String, String>();
            headers.put("Cache-Control", "no-cache");
            String encoding = mime.startsWith("text/") || mime.contains("javascript")
                    || mime.contains("json") || mime.contains("svg") || mime.contains("xml")
                    ? "utf-8" : null;
            return new WebResourceResponse(mime, encoding, 200, "OK", headers, in);
        } catch (IOException e) {
            return null;
        }
    }

    private static String mimeOf(String path) {
        String p = path.toLowerCase(Locale.US);
        if (p.endsWith(".html") || p.endsWith(".htm")) return "text/html";
        if (p.endsWith(".js") || p.endsWith(".mjs")) return "text/javascript";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".json")) return "application/json";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".webp")) return "image/webp";
        if (p.endsWith(".ico")) return "image/x-icon";
        if (p.endsWith(".woff2")) return "font/woff2";
        if (p.endsWith(".woff")) return "font/woff";
        if (p.endsWith(".ttf")) return "font/ttf";
        if (p.endsWith(".txt")) return "text/plain";
        return "application/octet-stream";
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
            webView.resumeTimers();
        }
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            webView.onPause();
            webView.pauseTimers();
        }
        super.onPause();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        moveTaskToBack(true);
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
