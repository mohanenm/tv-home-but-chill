package dev.tvhome;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Base64;
import android.text.format.DateFormat;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Home screen for Android TV / Google TV. The UI is a local web page (assets/index.html);
 * this class only lists apps, hands their banners to the page, and launches what the page asks for.
 */
public class MainActivity extends Activity {

    // Banners render at 1.1x the 320x180 tile so they stay sharp at focus scale.
    private static final int BANNER_W = 352;
    private static final int BANNER_H = 198;

    private WebView web;
    private boolean pageReady = false;
    private boolean resumed = false;
    private boolean stopped = true;
    private boolean rendererLost = false;
    private long pausedAt = 0;
    private volatile boolean appsChanged = false;
    private long lastRefresh = 0;
    private final Map<String, String> bannerCache = new ConcurrentHashMap<>();

    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent.getData() != null) bannerCache.remove(intent.getData().getSchemeSpecificPart());
            if (resumed) callJs("window.refresh && refresh(true)");
            else appsChanged = true; // picked up on the next resume
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        setContentView(createWebView());

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED);
        f.addAction(Intent.ACTION_PACKAGE_REPLACED);
        f.addDataScheme("package");
        registerReceiver(packageReceiver, f, Context.RECEIVER_NOT_EXPORTED); // system broadcasts still arrive

        // Alarms don't survive a reboot; the home screen starts at boot, so set them again here.
        Reminders.schedule(this);
    }

    private void recreateWebView() {
        WebView old = web;
        setContentView(createWebView());
        if (old != null) old.destroy();
    }

    private WebView createWebView() {
        pageReady = false;
        web = new WebView(this);
        web.setBackgroundColor(0xFF0E1012);
        // Keep the home screen's renderer from being the first thing reclaimed.
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false); // android_asset pages load without it
        s.setAllowContentAccess(false);
        s.setBlockNetworkLoads(true);
        s.setSupportZoom(false); // the page scales itself to the screen

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true; // the page never navigates anywhere
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // The system reclaimed the page's renderer (low memory). Start a fresh one instead of crashing.
                if (view == web) {
                    if (resumed) view.post(new Runnable() { public void run() { recreateWebView(); } });
                    else rendererLost = true; // wait until we're on screen again, so we don't get killed twice
                }
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "Launcher");
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        web.loadUrl("file:///android_asset/index.html");
        web.requestFocus();
        return web;
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (rendererLost) {
            rendererLost = false;
            recreateWebView();
        }
        web.onResume();
        web.resumeTimers();
        web.requestFocus();
        // Resumes can arrive in bursts (for example when the system retries a Home intent),
        // so only tell the page about one every couple of seconds unless apps changed.
        long now = android.os.SystemClock.elapsedRealtime();
        if (pageReady && (appsChanged || now - lastRefresh > 2000)) {
            callJs("window.refresh && refresh(" + appsChanged + ")");
            appsChanged = false;
            lastRefresh = now;
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        stopped = false;
    }

    @Override
    protected void onStop() {
        stopped = true;
        super.onStop();
    }

    @Override
    protected void onPause() {
        // Stop the page's timers while another app is on screen (so idle art can't open over a movie).
        resumed = false;
        pausedAt = android.os.SystemClock.elapsedRealtime();
        web.onPause();
        web.pauseTimers();
        super.onPause();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // Home pressed while already on the home screen: go back to the first tile.
        // (Coming home from another app keeps your place.)
        // Android pauses us before delivering this, and with the Home button helper the Google
        // screen flashes first, so "we were on screen a moment ago" is the test.
        boolean wasHome = !stopped || android.os.SystemClock.elapsedRealtime() - pausedAt < 1500;
        if (wasHome) callJs("window.onRemoteBack && onRemoteBack()");
    }

    @Override
    public void onBackPressed() {
        // A launcher has nothing to go back to; let the page reset focus instead.
        callJs("window.onRemoteBack && onRemoteBack()");
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(packageReceiver);
        web.destroy();
        super.onDestroy();
    }

    private void callJs(final String js) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (web != null) web.evaluateJavascript(js, null);
            }
        });
    }

    private String bannerFor(ResolveInfo ri, PackageManager pm) {
        ActivityInfo ai = ri.activityInfo;
        String key = ai.packageName;
        String cached = bannerCache.get(key);
        if (cached != null) return cached;

        String out = "";
        try {
            Drawable d = ai.loadBanner(pm);
            if (d == null) d = ai.applicationInfo.loadBanner(pm);
            if (d != null) {
                Bitmap bmp = Bitmap.createBitmap(BANNER_W, BANNER_H, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(bmp);
                d.setBounds(0, 0, BANNER_W, BANNER_H);
                d.draw(c);
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                bmp.compress(Bitmap.CompressFormat.PNG, 100, bytes);
                bmp.recycle();
                out = "data:image/png;base64," + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP);
            }
        } catch (Exception ignored) {
            // No banner: the page shows the app's name on a plain tile instead.
        }
        bannerCache.put(key, out);
        return out;
    }

    /** Methods the page can call. They run on a WebView background thread. */
    private class Bridge {

        @JavascriptInterface
        public String apps() {
            PackageManager pm = getPackageManager();
            Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
            List<ResolveInfo> found = pm.queryIntentActivities(query, 0);

            JSONArray list = new JSONArray();
            Set<String> seen = new HashSet<>();
            for (ResolveInfo ri : found) {
                String pkg = ri.activityInfo.packageName;
                if (pkg.equals(getPackageName()) || !seen.add(pkg)) continue;
                try {
                    JSONObject o = new JSONObject();
                    o.put("pkg", pkg);
                    o.put("label", String.valueOf(ri.loadLabel(pm)));
                    o.put("banner", bannerFor(ri, pm));
                    try {
                        PackageInfo pi = pm.getPackageInfo(pkg, 0);
                        o.put("version", pi.versionName == null ? "" : pi.versionName);
                        o.put("updated", pi.lastUpdateTime);
                    } catch (PackageManager.NameNotFoundException e) {
                        o.put("version", "");
                        o.put("updated", 0);
                    }
                    list.put(o);
                } catch (JSONException ignored) {
                }
            }
            return list.toString();
        }

        /** HDMI inputs, as [{id, label, connected}]. */
        @JavascriptInterface
        public String inputs() {
            JSONArray list = new JSONArray();
            try {
                TvInputManager tim = (TvInputManager) getSystemService(Context.TV_INPUT_SERVICE);
                if (tim == null) return "[]";
                for (TvInputInfo info : tim.getTvInputList()) {
                    if (info.getType() != TvInputInfo.TYPE_HDMI || info.getParentId() != null) continue;
                    if (info.isHidden(MainActivity.this)) continue;
                    CharSequence label = info.loadCustomLabel(MainActivity.this);
                    if (label == null || label.length() == 0) label = info.loadLabel(MainActivity.this);
                    JSONObject o = new JSONObject();
                    o.put("id", info.getId());
                    o.put("label", String.valueOf(label));
                    o.put("connected", tim.getInputState(info.getId()) != TvInputManager.INPUT_STATE_DISCONNECTED);
                    list.put(o);
                }
            } catch (Exception ignored) {
                // No TV input service on this device: the Inputs row just doesn't appear.
            }
            return list.toString();
        }

        @JavascriptInterface
        public void openInput(final String id) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Intent i = new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(id));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try {
                        startActivity(i);
                    } catch (Exception e) {
                        // The TV app didn't take the input link; open it so the input can be picked there.
                        Intent tv = getPackageManager().getLeanbackLaunchIntentForPackage("com.tcl.tv");
                        if (tv != null) {
                            tv.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            try { startActivity(tv); } catch (Exception ignored) { }
                        }
                    }
                }
            });
        }

        /** {bed: minutes after midnight or -1, brk: minutes or 0, mode, canShow: overlay allowed, canSleep} */
        @JavascriptInterface
        public String reminders() {
            try {
                JSONObject o = new JSONObject();
                o.put("bed", Reminders.bedtime(MainActivity.this));
                o.put("brk", Reminders.breakAfter(MainActivity.this));
                o.put("mode", Reminders.mode(MainActivity.this));
                o.put("canShow", Nudge.canShow(MainActivity.this));
                o.put("canSleep", HomeWatcher.canSleep());
                return o.toString();
            } catch (JSONException e) {
                return "{}";
            }
        }

        @JavascriptInterface
        public void setReminders(int bedMinutes, int breakMinutes, int mode) {
            Reminders.save(MainActivity.this, bedMinutes, breakMinutes, mode);
        }

        @JavascriptInterface
        public void testReminder() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Reminders.test(MainActivity.this.getApplicationContext());
                }
            });
        }

        /** Opens a link (from local.js) in the given app, or whatever handles it. */
        @JavascriptInterface
        public void openUrl(final String url, final String pkg) {
            if (url == null || !url.startsWith("https://")) return;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Intent i = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    if (pkg != null && !pkg.isEmpty()) i.setPackage(pkg);
                    try {
                        startActivity(i);
                    } catch (Exception e) {
                        i.setPackage(null);
                        try { startActivity(i); } catch (Exception ignored) { }
                    }
                }
            });
        }

        /** True if the package is installed and can be opened. */
        @JavascriptInterface
        public boolean has(String pkg) {
            PackageManager pm = getPackageManager();
            return pm.getLeanbackLaunchIntentForPackage(pkg) != null || pm.getLaunchIntentForPackage(pkg) != null;
        }

        @JavascriptInterface
        public void launch(final String pkg) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    PackageManager pm = getPackageManager();
                    Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
                    if (i == null) i = pm.getLaunchIntentForPackage(pkg);
                    if (i == null) return;
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try {
                        startActivity(i);
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        @JavascriptInterface
        public void openSettings() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        /** Follows the TV's 24-hour clock setting. */
        @JavascriptInterface
        public boolean is24h() {
            return DateFormat.is24HourFormat(MainActivity.this);
        }

        /** True when the system's "Remove animations" accessibility setting is on. */
        @JavascriptInterface
        public boolean reduceMotion() {
            ContentResolver cr = getContentResolver();
            return Settings.Global.getFloat(cr, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
        }
    }
}
