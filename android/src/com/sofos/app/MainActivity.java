package com.sofos.app;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.CookieManager;
import android.webkit.URLUtil;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.URL;
import java.util.Locale;

/**
 * Sofos para Android: busca la Mac con Sofos (`sofos --red`) en el mismo Wi-Fi y muestra su
 * interfaz. La Mac se encuentra por Bonjour (_sofos._tcp) o por la última dirección que funcionó.
 * El token de acceso viene incorporado en la APK (Config.TOKEN), así que no hay nada que escribir.
 */
public class MainActivity extends Activity {
    private static final String SERVICE_TYPE = "_sofos._tcp.";
    private static final int SEARCH_TIMEOUT_MS = 15000;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private WebView web;
    private TextView message;
    private View customView;
    private WebChromeClient.CustomViewCallback customCallback;
    private SharedPreferences prefs;

    private NsdManager nsd;
    private NsdManager.DiscoveryListener discovery;
    private WifiManager.MulticastLock multicastLock;
    private volatile String base; // http://ip:puerto ya verificado
    private boolean searching;
    private int searchId;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        prefs = getSharedPreferences("sofos", MODE_PRIVATE);

        root = new FrameLayout(this);
        web = new WebView(this);
        message = new TextView(this);
        message.setGravity(Gravity.CENTER);
        message.setTextSize(17);
        int pad = (int) (32 * getResources().getDisplayMetrics().density);
        message.setPadding(pad, pad, pad, pad);
        message.setOnClickListener(v -> search());
        ViewGroup.LayoutParams full = new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        root.addView(web, full);
        root.addView(message, full);
        setContentView(root);
        applySystemBars(getResources().getConfiguration());

        setupWebView();
        search();
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        applySystemBars(config);
    }

    /** Barras del sistema legibles: iconos oscuros con tema claro y al revés. */
    private void applySystemBars(Configuration config) {
        boolean night = (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        int background = night ? 0xFF1C1C1E : 0xFFFFFFFF;
        Window window = getWindow();
        window.setStatusBarColor(background);
        window.setNavigationBarColor(background);
        root.setBackgroundColor(background);
        message.setTextColor(night ? 0xFFF5F5F7 : 0xFF1D1D1F);
        window.getDecorView().setSystemUiVisibility(night ? 0
                : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    // ---------- Encontrar la Mac ----------

    private void search() {
        if (searching) return;
        searching = true;
        base = null;
        final int id = ++searchId;
        web.setVisibility(View.INVISIBLE);
        show("Buscando tu Mac en el Wi-Fi…");

        String last = prefs.getString("host", null);
        if (last != null) tryHostAsync(last);
        if (!Config.HOST.equals(last)) tryHostAsync(Config.HOST);
        startDiscovery();

        ui.postDelayed(() -> {
            if (id != searchId || base != null) return;
            stopDiscovery();
            searching = false;
            show("No encuentro la Mac con Sofos.\n\n"
                    + "• El celular y la Mac deben estar en el mismo Wi-Fi.\n"
                    + "• En la Mac, inicia Sofos con:  sofos --red\n\n"
                    + "Toca aquí para reintentar.");
        }, SEARCH_TIMEOUT_MS);
    }

    private void tryHostAsync(String hostPort) {
        new Thread(() -> {
            if (base == null && ping(hostPort)) ui.post(() -> connect(hostPort));
        }).start();
    }

    private static boolean ping(String hostPort) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://" + hostPort + "/api/remote/ping").openConnection();
            c.setConnectTimeout(2500);
            c.setReadTimeout(4000);
            c.setRequestProperty("X-Sofos-Token", Config.TOKEN);
            return c.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void connect(String hostPort) {
        if (base != null) return;
        base = "http://" + hostPort;
        searching = false;
        stopDiscovery();
        prefs.edit().putString("host", hostPort).apply();

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setCookie(base, "sofos_token=" + Config.TOKEN + "; Path=/");
        cookies.flush();

        message.setVisibility(View.GONE);
        web.setVisibility(View.VISIBLE);
        web.loadUrl(base + "/");
    }

    private void startDiscovery() {
        stopDiscovery();
        try {
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            multicastLock = wifi.createMulticastLock("sofos");
            multicastLock.setReferenceCounted(false);
            multicastLock.acquire();
        } catch (Exception ignored) {
        }
        nsd = (NsdManager) getSystemService(NSD_SERVICE);
        discovery = new NsdManager.DiscoveryListener() {
            @Override public void onServiceFound(NsdServiceInfo info) {
                if (!info.getServiceType().contains("_sofos._tcp")) return;
                try {
                    nsd.resolveService(info, new NsdManager.ResolveListener() {
                        @Override public void onServiceResolved(NsdServiceInfo s) {
                            if (s.getHost() instanceof Inet4Address) {
                                tryHostAsync(s.getHost().getHostAddress() + ":" + s.getPort());
                            }
                        }
                        @Override public void onResolveFailed(NsdServiceInfo s, int error) { }
                    });
                } catch (Exception ignored) {
                }
            }
            @Override public void onServiceLost(NsdServiceInfo info) { }
            @Override public void onDiscoveryStarted(String type) { }
            @Override public void onDiscoveryStopped(String type) { }
            @Override public void onStartDiscoveryFailed(String type, int error) { }
            @Override public void onStopDiscoveryFailed(String type, int error) { }
        };
        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery);
        } catch (Exception e) {
            discovery = null;
        }
    }

    private void stopDiscovery() {
        if (discovery != null && nsd != null) {
            try {
                nsd.stopServiceDiscovery(discovery);
            } catch (Exception ignored) {
            }
        }
        discovery = null;
        if (multicastLock != null && multicastLock.isHeld()) multicastLock.release();
    }

    private void show(String text) {
        message.setText(text);
        message.setVisibility(View.VISIBLE);
    }

    // ---------- WebView ----------

    private void setupWebView() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                if (base != null && url.toString().startsWith(base)) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, url));
                } catch (Exception ignored) {
                }
                return true;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) search(); // la Mac cambió de IP o Sofos se cerró
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse r) {
                if (request.isForMainFrame() && r.getStatusCode() == 401) {
                    web.setVisibility(View.INVISIBLE);
                    show("La Mac no reconoce esta app (cambió el token).\n\n"
                            + "Vuelve a generar e instalar la APK en la Mac:  android/build.sh");
                }
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onShowCustomView(View view, CustomViewCallback callback) {
                customView = view;
                customCallback = callback;
                root.addView(view, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                web.setVisibility(View.GONE);
            }

            @Override public void onHideCustomView() {
                if (customView == null) return;
                root.removeView(customView);
                customView = null;
                web.setVisibility(View.VISIBLE);
                if (customCallback != null) customCallback.onCustomViewHidden();
            }
        });

        // «Descargar» en Sofos: el archivo queda en Descargas del celular.
        web.setDownloadListener((url, userAgent, contentDisposition, mimeType, length) -> {
            try {
                String name = fileName(url, contentDisposition, mimeType);
                DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
                req.addRequestHeader("X-Sofos-Token", Config.TOKEN);
                req.setTitle(name);
                req.setMimeType(mimeType);
                req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
                ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(req);
                Toast.makeText(this, "Descargando " + name, Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "No se pudo descargar: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
    }

    /** Nombre original del archivo. URLUtil no entiende filename*=utf-8''… (nombres con tildes o espacios). */
    private static String fileName(String url, String contentDisposition, String mimeType) {
        String marker = "filename*=utf-8''";
        int at = contentDisposition == null ? -1 : contentDisposition.toLowerCase(Locale.ROOT).indexOf(marker);
        if (at >= 0) {
            String name = Uri.decode(contentDisposition.substring(at + marker.length()).split(";")[0].trim());
            name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
            if (!name.isEmpty() && !name.startsWith(".")) return name;
        }
        return URLUtil.guessFileName(url, contentDisposition, mimeType);
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        // Al volver a la app: si la Mac ya no responde en esa dirección, buscarla otra vez.
        final String current = base;
        if (current == null) return;
        new Thread(() -> {
            if (!ping(current.substring("http://".length()))) {
                ui.post(() -> { if (current.equals(base)) search(); });
            }
        }).start();
    }

    @Override
    protected void onPause() {
        web.onPause();
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (customView != null) {
            web.getWebChromeClient().onHideCustomView();
            return;
        }
        if (base == null || web.getVisibility() != View.VISIBLE) {
            super.onBackPressed();
            return;
        }
        web.evaluateJavascript("window.sofosBack ? sofosBack() : false", handled -> {
            if (!"true".equals(handled)) finish();
        });
    }

    @Override
    protected void onDestroy() {
        stopDiscovery();
        ui.removeCallbacksAndMessages(null);
        web.destroy();
        super.onDestroy();
    }
}
