package com.videoindirici.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 403 veren siteler için uygulama içi tarayıcı: kullanıcı siteyi açar, gerekli
 * doğrulama/girişi yapar; "Kullan ve İndir" ile o oturumun çerezleri ve
 * User-Agent'ı alınıp indirme tekrar başlatılır.
 */
public class TarayiciActivity extends Activity {
    private WebView webView;
    private Button kullanBtn;
    private String jobId;
    private String url;
    private boolean gonderildi = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        jobId = getIntent().getStringExtra("jobId");
        IndirmeYoneticisi y = IndirmeYoneticisi.ornek(this);
        IndirmeYoneticisi.Job job = y.isBul(jobId);
        if (job == null) {
            Toast.makeText(this, "İndirme işi bulunamadı.", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        url = job.url;

        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(Color.rgb(7, 10, 18));
            getWindow().setNavigationBarColor(Color.rgb(7, 10, 18));
        }

        LinearLayout kok = new LinearLayout(this);
        kok.setOrientation(LinearLayout.VERTICAL);
        kok.setBackgroundColor(Color.rgb(7, 10, 18));

        // Üst çubuk
        LinearLayout ust = new LinearLayout(this);
        ust.setOrientation(LinearLayout.HORIZONTAL);
        ust.setGravity(Gravity.CENTER_VERTICAL);
        ust.setBackgroundColor(Color.rgb(17, 22, 40));
        int pad = dp(8);
        ust.setPadding(pad, pad, pad, pad);

        Button vazgec = new Button(this);
        vazgec.setText("Vazgeç");
        vazgec.setAllCaps(false);
        vazgec.setTextColor(Color.rgb(200, 208, 230));
        vazgec.setBackground(stil(Color.rgb(34, 40, 66)));
        vazgec.setOnClickListener(v -> finish());
        ust.addView(vazgec, lp(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView baslik = new TextView(this);
        baslik.setText("Siteyi doğrula");
        baslik.setTextColor(Color.WHITE);
        baslik.setTextSize(15);
        baslik.setTypeface(Typeface.DEFAULT_BOLD);
        baslik.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        ust.addView(baslik, blp);

        kullanBtn = new Button(this);
        kullanBtn.setText("Kullan ve İndir");
        kullanBtn.setAllCaps(false);
        kullanBtn.setTextColor(Color.WHITE);
        kullanBtn.setTypeface(Typeface.DEFAULT_BOLD);
        kullanBtn.setBackground(stil(Color.rgb(99, 102, 241)));
        kullanBtn.setOnClickListener(v -> kullanVeIndir());
        ust.addView(kullanBtn, lp(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        kok.addView(ust);

        // Bilgi satırı
        TextView bilgi = new TextView(this);
        bilgi.setText("Sayfadaki doğrulamayı/girişi tamamla, sonra \"Kullan ve İndir\"e bas.");
        bilgi.setTextColor(Color.rgb(150, 160, 190));
        bilgi.setTextSize(12);
        bilgi.setPadding(dp(12), dp(8), dp(12), dp(8));
        kok.addView(bilgi);

        final TextView durum = new TextView(this);
        durum.setText("Yükleniyor…");
        durum.setTextColor(Color.rgb(130, 140, 170));
        durum.setTextSize(12);
        durum.setPadding(dp(12), 0, dp(12), dp(6));
        kok.addView(durum);

        final ProgressBar ilerleme = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        ilerleme.setIndeterminate(true);
        kok.addView(ilerleme, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(3)));

        // WebView
        webView = new WebView(this);
        webView.setBackgroundColor(Color.rgb(7, 10, 18));
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        // WebView'in "; wv" içeren varsayılan kimliğini gizle (bazı siteler boş sayfa döndürür)
        s.setUserAgentString("Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36");
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(webView, true);
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsAlert(WebView v, String u, String message, final android.webkit.JsResult result) {
                try {
                    new android.app.AlertDialog.Builder(TarayiciActivity.this)
                            .setTitle("Site")
                            .setMessage(message)
                            .setPositiveButton(android.R.string.ok, (d, w) -> result.confirm())
                            .setOnCancelListener(d -> result.confirm())
                            .show();
                } catch (Throwable t) {
                    result.confirm();
                }
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView v, String u, String message, final android.webkit.JsResult result) {
                try {
                    new android.app.AlertDialog.Builder(TarayiciActivity.this)
                            .setTitle("Site")
                            .setMessage(message)
                            .setPositiveButton(android.R.string.ok, (d, w) -> result.confirm())
                            .setNegativeButton(android.R.string.cancel, (d, w) -> result.cancel())
                            .setOnCancelListener(d -> result.cancel())
                            .show();
                } catch (Throwable t) {
                    result.cancel();
                }
                return true;
            }
        });
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String u) {
                ilerleme.setVisibility(View.GONE);
                durum.setText("Sayfa yüklendi. Doğrulamayı yapıp \"Kullan ve İndir\"e bas.");
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                if (req != null && req.isForMainFrame()) {
                    ilerleme.setVisibility(View.GONE);
                    durum.setText("Yüklenemedi: " + err.getDescription());
                }
            }

            @Override
            @SuppressWarnings("deprecation")
            public void onReceivedError(WebView view, int code, String desc, String failingUrl) {
                ilerleme.setVisibility(View.GONE);
                durum.setText("Yüklenemedi: " + desc);
            }
        });
        kok.addView(webView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(kok);
        webView.loadUrl(url);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private GradientDrawable stil(int renk) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(renk);
        g.setCornerRadius(dp(12));
        return g;
    }

    private void kullanVeIndir() {
        if (gonderildi || webView == null) return;
        gonderildi = true;
        kullanBtn.setEnabled(false);
        kullanBtn.setText("Alınıyor…");
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.flush();
            String cookieStr = cm.getCookie(url);
            if (cookieStr == null || cookieStr.trim().isEmpty()) {
                gonderildi = false;
                kullanBtn.setEnabled(true);
                kullanBtn.setText("Kullan ve İndir");
                Toast.makeText(this, "Çerez bulunamadı; sayfanın yüklenmesini bekle.", Toast.LENGTH_SHORT).show();
                return;
            }
            String ua = webView.getSettings().getUserAgentString();
            Uri u = Uri.parse(url);
            String host = u.getHost() == null ? "" : u.getHost();
            String domain = host.startsWith("www.") ? host.substring(4) : host;

            StringBuilder sb = new StringBuilder();
            sb.append("# Netscape HTTP Cookie File\n");
            for (String parca : cookieStr.split(";")) {
                String p = parca.trim();
                int esit = p.indexOf('=');
                if (esit <= 0) continue;
                String ad = p.substring(0, esit).trim();
                String deger = p.substring(esit + 1).trim();
                if (ad.isEmpty()) continue;
                // alanlar: domain, includeSubdomains, path, secure, expiry, name, value
                sb.append(domain.isEmpty() ? host : "." + domain)
                        .append("\tTRUE\t/\tTRUE\t0\t")
                        .append(ad).append('\t').append(deger).append('\n');
            }
            IndirmeYoneticisi y = IndirmeYoneticisi.ornek(this);
            y.cerezKaydet(sb.toString(), ua);
            String sonuc = y.tekrarDene(jobId);
            if (sonuc.contains("\"ok\":true")) {
                Toast.makeText(this, "Çerezler alındı, indirme tekrar başladı.", Toast.LENGTH_SHORT).show();
                finish();
            } else {
                gonderildi = false;
                kullanBtn.setEnabled(true);
                kullanBtn.setText("Kullan ve İndir");
                Toast.makeText(this, "İndirme tekrar başlatılamadı.", Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable t) {
            gonderildi = false;
            kullanBtn.setEnabled(true);
            kullanBtn.setText("Kullan ve İndir");
            Toast.makeText(this, "Çerezler alınamadı.", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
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
