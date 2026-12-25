package com.wpcapucho.terminalrede;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Terminal Rede: diagnóstico de rede em estilo terminal.
 * Wi-Fi, scanner da rede local, velocidade, sub-rede e DNS.
 * Sem anúncios e sem rastreadores; rede só quando o usuário pede.
 */
public class MainActivity extends Activity {

    private WebView webView;
    private final ExecutorService pool = Executors.newFixedThreadPool(24);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        webView = new WebView(this);
        webView.setBackgroundColor(0xFF0B0F0C);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(false);
        // O usuário pede os testes de rede por comando; a página é local.
        settings.setBlockNetworkLoads(false);

        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient());
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.addJavascriptInterface(new NetBridge(), "NetNative");

        setContentView(webView);
        esconderBarras();
        webView.loadUrl("file:///android_asset/index.html");
    }

    private void js(final String code) {
        if (webView == null) return;
        webView.post(new Runnable() {
            @Override public void run() {
                if (webView != null) webView.evaluateJavascript(code, null);
            }
        });
    }

    private void callback(String name, JSONObject data) {
        js("window.__netCb&&window.__netCb(" + JSONObject.quote(name) + ","
                + data.toString() + ")");
    }

    public class NetBridge {

        @JavascriptInterface
        public boolean isNative() { return true; }

        @JavascriptInterface
        public void requestLocation() {
            if (Build.VERSION.SDK_INT >= 23
                    && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(
                        new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, 42);
            }
        }

        @JavascriptInterface
        public String wifiInfo() {
            JSONObject o = new JSONObject();
            try {
                WifiManager wm = (WifiManager) getApplicationContext()
                        .getSystemService(Context.WIFI_SERVICE);
                o.put("enabled", wm != null && wm.isWifiEnabled());
                if (wm != null) {
                    WifiInfo info = wm.getConnectionInfo();
                    if (info != null) {
                        String ssid = info.getSSID();
                        if (ssid != null) ssid = ssid.replace("\"", "");
                        o.put("ssid", ssid == null ? "" : ssid);
                        o.put("bssid", info.getBSSID() == null ? "" : info.getBSSID());
                        o.put("rssi", info.getRssi());
                        o.put("level", WifiManager.calculateSignalLevel(info.getRssi(), 5));
                        o.put("linkSpeed", info.getLinkSpeed());
                        o.put("frequency", info.getFrequency());
                        int ip = info.getIpAddress();
                        o.put("ip", (ip & 0xff) + "." + ((ip >> 8) & 0xff) + "."
                                + ((ip >> 16) & 0xff) + "." + ((ip >> 24) & 0xff));
                    }
                    int gw = wm.getDhcpInfo() != null ? wm.getDhcpInfo().gateway : 0;
                    o.put("gateway", (gw & 0xff) + "." + ((gw >> 8) & 0xff) + "."
                            + ((gw >> 16) & 0xff) + "." + ((gw >> 24) & 0xff));
                    int dns1 = wm.getDhcpInfo() != null ? wm.getDhcpInfo().dns1 : 0;
                    o.put("dns", (dns1 & 0xff) + "." + ((dns1 >> 8) & 0xff) + "."
                            + ((dns1 >> 16) & 0xff) + "." + ((dns1 >> 24) & 0xff));
                }
                ConnectivityManager cm = (ConnectivityManager)
                        getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    Network net = cm.getActiveNetwork();
                    NetworkCapabilities caps = net != null
                            ? cm.getNetworkCapabilities(net) : null;
                    o.put("transport", caps == null ? "nenhuma"
                            : caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                            ? "wifi"
                            : caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                            ? "dados móveis" : "outra");
                    LinkProperties lp = net != null ? cm.getLinkProperties(net) : null;
                    if (lp != null && lp.getDnsServers() != null
                            && !lp.getDnsServers().isEmpty()) {
                        o.put("dns", lp.getDnsServers().get(0).getHostAddress());
                    }
                }
            } catch (Exception e) {
                try { o.put("error", String.valueOf(e.getMessage())); }
                catch (Exception ignored) { }
            }
            return o.toString();
        }

        @JavascriptInterface
        public void scanWifi() {
            final WifiManager wm = (WifiManager) getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm == null) {
                JSONObject o = new JSONObject();
                try { o.put("error", "sem Wi-Fi neste aparelho"); }
                catch (Exception ignored) { }
                callback("scan", o);
                return;
            }
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    try { unregisterReceiver(this); } catch (Exception ignored) { }
                    JSONObject o = new JSONObject();
                    try {
                        JSONArray arr = new JSONArray();
                        List<ScanResult> results = wm.getScanResults();
                        if (results != null) {
                            sortByLevel(results);
                            for (ScanResult r : results) {
                                JSONObject n = new JSONObject();
                                n.put("ssid", r.SSID == null || r.SSID.isEmpty()
                                        ? "(oculta)" : r.SSID);
                                n.put("bssid", r.BSSID);
                                n.put("level", r.level);
                                n.put("frequency", r.frequency);
                                n.put("channel", channelOf(r.frequency));
                                n.put("security", securityOf(r.capabilities));
                                arr.put(n);
                            }
                        }
                        o.put("networks", arr);
                    } catch (Exception e) {
                        try { o.put("error", String.valueOf(e.getMessage())); }
                        catch (Exception ignored) { }
                    }
                    callback("scan", o);
                }
            };
            registerReceiver(receiver,
                    new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION));
            boolean started;
            try { started = wm.startScan(); } catch (Exception e) { started = false; }
            if (!started) {
                // Android limita scans seguidos; devolve o último resultado.
                try { unregisterReceiver(receiver); } catch (Exception ignored) { }
                JSONObject o = new JSONObject();
                try {
                    JSONArray arr = new JSONArray();
                    List<ScanResult> results = wm.getScanResults();
                    if (results != null) {
                        sortByLevel(results);
                        for (ScanResult r : results) {
                            JSONObject n = new JSONObject();
                            n.put("ssid", r.SSID == null || r.SSID.isEmpty()
                                    ? "(oculta)" : r.SSID);
                            n.put("bssid", r.BSSID);
                            n.put("level", r.level);
                            n.put("frequency", r.frequency);
                            n.put("channel", channelOf(r.frequency));
                            n.put("security", securityOf(r.capabilities));
                            arr.put(n);
                        }
                    }
                    o.put("networks", arr);
                    o.put("cached", true);
                } catch (Exception e) {
                    try { o.put("error", String.valueOf(e.getMessage())); }
                    catch (Exception ignored) { }
                }
                callback("scan", o);
            }
        }

        private void sortByLevel(List<ScanResult> results) {
            for (int i = 0; i < results.size(); i++) {
                for (int j = i + 1; j < results.size(); j++) {
                    if (results.get(j).level > results.get(i).level) {
                        ScanResult tmp = results.get(i);
                        results.set(i, results.get(j));
                        results.set(j, tmp);
                    }
                }
            }
        }

        private int channelOf(int freq) {
            if (freq >= 2412 && freq <= 2472) return (freq - 2407) / 5;
            if (freq == 2484) return 14;
            if (freq >= 5000 && freq < 6000) return (freq - 5000) / 5;
            if (freq >= 5955) return (freq - 5950) / 5;
            return 0;
        }

        private String securityOf(String caps) {
            if (caps == null) return "?";
            if (caps.contains("WPA3")) return "WPA3";
            if (caps.contains("WPA2")) return "WPA2";
            if (caps.contains("WPA")) return "WPA";
            if (caps.contains("WEP")) return "WEP";
            return "aberta";
        }

        @JavascriptInterface
        public void lanScan(final String prefix) {
            pool.execute(new Runnable() {
                @Override public void run() {
                    JSONObject o = new JSONObject();
                    try {
                        JSONArray found = new JSONArray();
                        List<Future<String>> futures = new ArrayList<>();
                        for (int i = 1; i <= 254; i++) {
                            final String host = prefix + "." + i;
                            futures.add(pool.submit(new Callable<String>() {
                                @Override public String call() {
                                try {
                                    InetAddress addr = InetAddress.getByName(host);
                                    long t0 = System.currentTimeMillis();
                                    if (addr.isReachable(450)) {
                                        long ms = System.currentTimeMillis() - t0;
                                        String name = addr.getCanonicalHostName();
                                        JSONObject d = new JSONObject();
                                        d.put("ip", host);
                                        d.put("name", name.equals(host) ? "" : name);
                                        d.put("ms", ms);
                                        return d.toString();
                                    }
                                } catch (Exception ignored) { }
                                return null;
                                }
                            }));
                        }
                        for (Future<String> f : futures) {
                            try {
                                String v = f.get(6, TimeUnit.SECONDS);
                                if (v != null) found.put(new JSONObject(v));
                            } catch (Exception ignored) { }
                        }
                        o.put("devices", found);
                    } catch (Exception e) {
                        try { o.put("error", String.valueOf(e.getMessage())); }
                        catch (Exception ignored) { }
                    }
                    callback("lan", o);
                }
            });
        }

        @JavascriptInterface
        public void ping(final String host, final int count) {
            pool.execute(new Runnable() {
                @Override public void run() {
                    JSONObject o = new JSONObject();
                    try {
                        JSONArray times = new JSONArray();
                        String ip = "";
                        for (int i = 0; i < count; i++) {
                            long t0 = System.currentTimeMillis();
                            boolean ok = false;
                            try {
                                InetAddress addr = InetAddress.getByName(host);
                                ip = addr.getHostAddress();
                                ok = addr.isReachable(2000);
                            } catch (Exception ignored) { }
                            times.put(ok ? (System.currentTimeMillis() - t0) : -1);
                            Thread.sleep(180);
                        }
                        o.put("host", host);
                        o.put("ip", ip);
                        o.put("times", times);
                    } catch (Exception e) {
                        try { o.put("error", String.valueOf(e.getMessage())); }
                        catch (Exception ignored) { }
                    }
                    callback("ping", o);
                }
            });
        }

        @JavascriptInterface
        public void dnsLookup(final String host) {
            pool.execute(new Runnable() {
                @Override public void run() {
                    JSONObject o = new JSONObject();
                    try {
                        long t0 = System.currentTimeMillis();
                        InetAddress[] all = InetAddress.getAllByName(host);
                        JSONArray arr = new JSONArray();
                        for (InetAddress a : all) arr.put(a.getHostAddress());
                        o.put("host", host);
                        o.put("addresses", arr);
                        o.put("ms", System.currentTimeMillis() - t0);
                    } catch (Exception e) {
                        try {
                            o.put("host", host);
                            o.put("error", "não resolveu: " + e.getMessage());
                        } catch (Exception ignored) { }
                    }
                    callback("dns", o);
                }
            });
        }

        @JavascriptInterface
        public void portScan(final String host) {
            pool.execute(new Runnable() {
                @Override public void run() {
                    int[] ports = {21, 22, 23, 25, 53, 80, 110, 139, 143, 443,
                            445, 554, 631, 993, 995, 1723, 3306, 3389, 5060,
                            8000, 8080, 8443, 9100};
                    JSONObject o = new JSONObject();
                    try {
                        JSONArray open = new JSONArray();
                        List<Future<Integer>> futures = new ArrayList<>();
                        for (final int port : ports) {
                            futures.add(pool.submit(new Callable<Integer>() {
                                @Override public Integer call() {
                                try (Socket s = new Socket()) {
                                    s.connect(new InetSocketAddress(host, port), 700);
                                    return port;
                                } catch (Exception e) {
                                    return -1;
                                }
                                }
                            }));
                        }
                        for (Future<Integer> f : futures) {
                            try {
                                int v = f.get(4, TimeUnit.SECONDS);
                                if (v > 0) open.put(v);
                            } catch (Exception ignored) { }
                        }
                        o.put("host", host);
                        o.put("open", open);
                    } catch (Exception e) {
                        try { o.put("error", String.valueOf(e.getMessage())); }
                        catch (Exception ignored) { }
                    }
                    callback("ports", o);
                }
            });
        }

        @JavascriptInterface
        public String interfaces() {
            JSONArray arr = new JSONArray();
            try {
                List<NetworkInterface> ifs =
                        Collections.list(NetworkInterface.getNetworkInterfaces());
                for (NetworkInterface ni : ifs) {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                    for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                        JSONObject o = new JSONObject();
                        o.put("name", ni.getName());
                        o.put("ip", a.getHostAddress());
                        arr.put(o);
                    }
                }
            } catch (Exception ignored) { }
            return arr.toString();
        }
    }

    private void esconderBarras() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.statusBars()
                        | WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) esconderBarras();
    }

    @Override
    protected void onPause() {
        if (webView != null) webView.onPause();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) webView.onResume();
        esconderBarras();
    }

    @Override
    protected void onDestroy() {
        pool.shutdownNow();
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        finish();
    }
}
