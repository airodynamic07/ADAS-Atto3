package com.airodynamic.adas;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * The current song's video, in its own small window over the Now playing card (user, 2026-11-13):
 * YouTube's mobile site in Android's own browser engine (2026-11-14), own process (":video"), never full screen. It plays while
 * driving for the passenger (Settings can limit it to P). ✕ closes it and the music app plays again.
 */
public class VideoActivity extends Activity {
    static final String X = "x", Y = "y", W = "w", H = "h", Q = "q", THEME = "theme", BIG = "big", BIGBOX = "bigbox";
    static final String URL = "url";
    static final String ACTION_SIZE = "com.airodynamic.adas.VIDEO_SIZE", ACTION_SIZED = "com.airodynamic.adas.VIDEO_SIZED";
    /** is the song video window open? (kept in a pref: it runs in another process) */
    static boolean isOpen(android.content.Context c) {
        return c.getSharedPreferences("video_win", MODE_MULTI_PROCESS).getLong("openAt", 0) > 0;
    }
    private int[] smallBox, bigBox;
    private boolean big;
    private android.widget.Button sizeB;
    /** ⤢ big: the size and place of big Ghost Race; ⤡ back over the music box (user, 2026-12-06) */
    private void setBig(boolean b) {
        int[] r = b ? bigBox : smallBox;
        if (r == null) return;
        boolean changed = big != b;
        big = b;
        if (changed) try { sendBroadcast(new Intent(ACTION_SIZED).setPackage(getPackageName()).putExtra("big", b)); } catch (Throwable ignored) { }
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.x = r[0]; lp.y = r[1]; lp.width = r[2]; lp.height = r[3];
        getWindow().setAttributes(lp);
        if (sizeB != null) { sizeB.setText(b ? "⤡" : "⤢"); }
        // (2026-12-06) after a size change YouTube's player only played half a second at a time: reload the video in
        // place, at the same second, so it starts fresh at the new size
        if (changed && !seekOff && web != null) web.evaluateJavascript("(function(){var v=document.querySelector('video');"
                + "var m=location.href.match(/[?&]v=([^&#]+)/);return m?m[1]+','+(v?Math.floor(v.currentTime):0):'';})()", res -> {
            try {
                String t = res == null ? "" : res.replace("\"", "");
                String[] p = t.split(",");
                if (p.length < 2 || p[0].isEmpty() || web == null) return;
                unmuteNext = true;   // (Air 2026-12-09) the reloaded video came back muted / paused
                web.loadUrl("https://m.youtube.com/watch?v=" + android.net.Uri.encode(p[0]) + "&t=" + Integer.parseInt(p[1].trim()) + "s");
            } catch (Throwable ignored) { }
        });
    }
    private android.webkit.WebView web;
    /** (Air 2026-12-09: "big ⇄ small, the video pauses or is muted, I have to tap Unmute") after the size change
     *  reloads the video, YouTube starts it muted (its rule for videos that start by themselves): for 12 s keep
     *  it playing with the sound on, through YouTube's own player and its Unmute button too */
    private volatile boolean unmuteNext;
    private static final String UNMUTE_JS = "(function(){var n=0,t=setInterval(function(){n++;try{"
            + "var mp=document.getElementById('movie_player');"
            + "if(mp&&mp.isMuted&&mp.isMuted())mp.unMute();if(mp&&mp.setVolume)mp.setVolume(100);"
            + "var v=document.querySelector('video');"
            + "if(v){if(v.muted)v.muted=false;if(v.volume<0.5)v.volume=1;if(v.paused&&v.readyState>1){var p=v.play();if(p&&p.catch)p.catch(function(){});}}"
            + "var b=document.querySelector('.ytp-unmute,.ytmUnmuteButton,ytm-unmute-button,button[aria-label*=\"nmute\"]');"
            + "if(b&&b.offsetParent!==null)b.click();"
            + "}catch(e){}if(n>=24)clearInterval(t);},500);})()";
    private TextView status;
    private boolean fit;
    static int live;   // windows alive in this process

    static void open(Activity from, int x, int y, int w, int h, String query, String theme) { open(from, x, y, w, h, query, theme, null, false); }
    static void open(Activity from, int x, int y, int w, int h, String query, String theme, int[] bigBox, boolean big) { open(from, x, y, w, h, query, theme, bigBox, big, null); }
    static void open(Activity from, int x, int y, int w, int h, String query, String theme, int[] bigBox, boolean big, String url) {
        from.startActivity(new Intent(from, VideoActivity.class).putExtra(X, x).putExtra(Y, y).putExtra(W, w).putExtra(H, h)
                .putExtra(Q, query).putExtra(THEME, theme).putExtra(BIGBOX, bigBox).putExtra(BIG, big).putExtra(URL, url));
        from.overridePendingTransition(0, 0);
    }

    @Override protected void onCreate(Bundle b) {
        // (2026-11-14) Android's own browser engine in its own process: Firefox's engine stayed on "Loading…" on the car.
        // A second process using it needs its own data folder.
        try { android.webkit.WebView.setDataDirectorySuffix("video"); } catch (Throwable ignored) { }
        super.onCreate(b);
        live++;
        Intent in = getIntent();
        Window win = getWindow();
        win.requestFeature(Window.FEATURE_NO_TITLE);
        win.setBackgroundDrawableResource(android.R.color.transparent);
        win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        win.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        WindowManager.LayoutParams lp = win.getAttributes();
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = in.getIntExtra(X, 0); lp.y = in.getIntExtra(Y, 0);
        lp.width = in.getIntExtra(W, 600); lp.height = in.getIntExtra(H, 400);
        lp.windowAnimations = 0;
        win.setAttributes(lp);
        smallBox = new int[]{lp.x, lp.y, lp.width, lp.height};
        bigBox = in.getIntArrayExtra(BIGBOX);
        getSharedPreferences("video_win", MODE_MULTI_PROCESS).edit().putLong("openAt", System.currentTimeMillis()).apply();
        setFinishOnTouchOutside(false);

        Theme th = new Prefs(this).theme();
        String t = in.getStringExtra(THEME);
        int frameCol = "red".equals(t) ? 0xFF6B1018 : "white".equals(t) ? 0xFF9AA0A8 : 0xFF1C3D78;
        FrameLayout root = new FrameLayout(this);
        android.graphics.drawable.GradientDrawable g = Ui.round(Color.BLACK, 0, 14, this);
        g.setStroke(Ui.dp(this, 2), frameCol);
        root.setBackground(g);
        int bw = Ui.dp(this, 2);
        root.setPadding(bw, bw, bw, bw);
        try {
            String q = in.getStringExtra(Q);
            String url = "https://m.youtube.com/results?search_query=" + android.net.Uri.encode((q == null ? "" : q) + " official video");
            // (test, 2026-12-06) Netflix's website: it plays only in computer browsers, so this window says it is one
            // and allows copy-protected video. Netflix may still refuse.
            final boolean site = in.getStringExtra(URL) != null;
            if (site) url = in.getStringExtra(URL);
            web = new android.webkit.WebView(this);
            android.webkit.WebSettings ws = web.getSettings();
            ws.setJavaScriptEnabled(true);
            ws.setDomStorageEnabled(true);
            ws.setMediaPlaybackRequiresUserGesture(false);
            ws.setUseWideViewPort(true);
            ws.setLoadWithOverviewMode(true);
            web.setBackgroundColor(Color.BLACK);
            if (site) {
                ws.setUserAgentString("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
                android.webkit.CookieManager.getInstance().setAcceptCookie(true);
                android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
                seekOff = true;   // Netflix has its own controls (moving its video from outside breaks it)
            }
            final String fitCss = asset("ytfit/fit.css"), fitJs = asset("ytfit/fit.js");
            web.setWebViewClient(new android.webkit.WebViewClient() {
                @Override public void onPageStarted(android.webkit.WebView v, String u, android.graphics.Bitmap f) { show("Loading…"); fit(v); }
                @Override public void onPageFinished(android.webkit.WebView v, String u) { show(null); fit(v); if (unmuteNext) { unmuteNext = false; v.evaluateJavascript(UNMUTE_JS, null); } }
                @Override public void onReceivedError(android.webkit.WebView v, android.webkit.WebResourceRequest r, android.webkit.WebResourceError e) {
                    if (r.isForMainFrame()) show("Error: " + e.getDescription());
                }
                /** only the video, filling the box: the same rules as before, put into the page (user, 2026-11-13) */
                private void fit(android.webkit.WebView v) {
                    if (site) return;
                    v.evaluateJavascript("(function(){if(!document.getElementById('natee-fit')){var s=document.createElement('style');s.id='natee-fit';"
                            + "s.textContent=" + org.json.JSONObject.quote(fitCss) + ";(document.head||document.documentElement).appendChild(s);"
                            + fitJs + "}})()", null);
                }
            });
            web.setWebChromeClient(new android.webkit.WebChromeClient() {
                @Override public void onPermissionRequest(android.webkit.PermissionRequest r) {
                    // copy-protected video (Netflix) only; nothing else (camera, mic) is given
                    // YouTube gets none (2026-12-06): with it allowed, music videos played half a second and stopped
                    if (!site) { r.deny(); return; }
                    java.util.List<String> ok = new java.util.ArrayList<>();
                    for (String s : r.getResources()) if (android.webkit.PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(s)) ok.add(s);
                    if (ok.isEmpty()) r.deny(); else r.grant(ok.toArray(new String[0]));
                }
            });
            root.addView(web, new FrameLayout.LayoutParams(-1, -1));
            status = Ui.text(this, "", 13, Color.WHITE, false);
            status.setBackgroundColor(0xB0000000);
            status.setPadding(16, 8, 16, 8);
            status.setVisibility(android.view.View.GONE);
            root.addView(status, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START));
            web.loadUrl(url);
        } catch (Throwable e) {
            TextView err = Ui.text(this, "Video couldn't start (" + e.getClass().getSimpleName() + ")", 15, Color.WHITE, true);
            err.setGravity(Gravity.CENTER);
            root.addView(err, new FrameLayout.LayoutParams(-1, -1));
        }
        android.widget.Button close = Ui.chip(this, "✕", false, th, v -> finish());
        close.setAlpha(0.85f);
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 40), Gravity.TOP | Gravity.END);
        cl.topMargin = cl.rightMargin = Ui.dp(this, 4);
        root.addView(close, cl);
        // ⤢ big / ⤡ small (2026-12-06), left of the fill / fit button
        sizeB = Ui.chip(this, "⤢", false, th, v -> setBig(!big));
        sizeB.setAlpha(0.85f);
        FrameLayout.LayoutParams zl = new FrameLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 40), Gravity.TOP | Gravity.END);
        zl.topMargin = Ui.dp(this, 4); zl.rightMargin = Ui.dp(this, 100);
        if (bigBox != null) root.addView(sizeB, zl);
        // ▣ fill (no bars, sides trimmed) ⇄ fit (whole picture with bars) (user, 2026-11-13; was ⤢ until 2026-12-06)
        android.widget.Button fitB = Ui.chip(this, "▣", false, th, v -> {
            fit = !fit;
            if (web != null) web.evaluateJavascript("location.hash='" + (fit ? "natee-fit" : "natee-fill") + "';", null);
        });
        fitB.setAlpha(0.85f);
        FrameLayout.LayoutParams fl = new FrameLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 40), Gravity.TOP | Gravity.END);
        fl.topMargin = Ui.dp(this, 4); fl.rightMargin = Ui.dp(this, 52);
        root.addView(fitB, fl);
        // time bar (2026-12-06): touch the video and it shows for 4 s, drag to move in the video
        seekRow = new android.widget.LinearLayout(this);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        seekRow.setBackground(Ui.round(0xCC000000, 0, 12, this));
        seekRow.setPadding(Ui.dp(this, 10), Ui.dp(this, 2), Ui.dp(this, 10), Ui.dp(this, 2));
        seekPos = Ui.text(this, "0:00", 13, Color.WHITE, false);
        seekLen = Ui.text(this, "0:00", 13, Color.WHITE, false);
        seek = new android.widget.SeekBar(this);
        seek.setMax(1000);
        seek.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar s, int v, boolean user) { if (user && vidLen > 0) seekPos.setText(mmss(vidLen * v / 1000)); }
            @Override public void onStartTrackingTouch(android.widget.SeekBar s) { dragging = true; }
            @Override public void onStopTrackingTouch(android.widget.SeekBar s) {
                dragging = false;
                if (web != null && vidLen > 0) web.evaluateJavascript("(function(){var v=document.querySelector('video');if(v)v.currentTime="
                        + (vidLen * s.getProgress() / 1000.0) + ";})()", null);
            }
        });
        seekRow.addView(seekPos);
        seekRow.addView(seek, new android.widget.LinearLayout.LayoutParams(0, Ui.dp(this, 40), 1f));
        seekRow.addView(seekLen);
        seekRow.setVisibility(android.view.View.GONE);
        FrameLayout.LayoutParams srl = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        srl.leftMargin = srl.rightMargin = srl.bottomMargin = Ui.dp(this, 6);
        root.addView(seekRow, srl);
        setContentView(root);
        registerReceiver(closeRx, new android.content.IntentFilter(InfoPanel.ACTION_VIDEO_CLOSE));
        registerReceiver(sizeRx, new android.content.IntentFilter(ACTION_SIZE));
        if (in.getBooleanExtra(BIG, false)) setBig(true);
    }
    private final android.content.BroadcastReceiver sizeRx = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, Intent i) { setBig(i.getBooleanExtra("big", true)); }
    };
    private final android.content.BroadcastReceiver closeRx = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, Intent i) { finish(); }
    };

    private android.widget.LinearLayout seekRow;
    private android.widget.SeekBar seek;
    private TextView seekPos, seekLen;
    private double vidLen;
    private boolean dragging, seekOff;
    private long seekUntil;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private static String mmss(double sec) { long s = (long) sec; return (s / 60) + ":" + String.format(java.util.Locale.US, "%02d", s % 60); }
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        if (seekRow != null && !seekOff) {
            seekUntil = android.os.SystemClock.uptimeMillis() + 4000;
            if (seekRow.getVisibility() != android.view.View.VISIBLE) { seekRow.setVisibility(android.view.View.VISIBLE); ui.removeCallbacks(seekTick); ui.post(seekTick); }
        }
        return super.dispatchTouchEvent(e);
    }
    private final Runnable seekTick = new Runnable() {
        @Override public void run() {
            if (seekRow == null) return;
            if (!dragging && android.os.SystemClock.uptimeMillis() > seekUntil) { seekRow.setVisibility(android.view.View.GONE); return; }
            if (web != null && !dragging) web.evaluateJavascript("(function(){var v=document.querySelector('video');return v?v.currentTime+','+v.duration:'';})()", r -> {
                try {
                    String t = r == null ? "" : r.replace("\"", "");
                    String[] p = t.split(",");
                    if (p.length < 2) return;
                    double pos = Double.parseDouble(p[0]), len = Double.parseDouble(p[1]);
                    if (len > 0 && !Double.isInfinite(len) && !Double.isNaN(len)) {
                        vidLen = len;
                        seek.setProgress((int) (pos * 1000 / len));
                        seekPos.setText(mmss(pos)); seekLen.setText(mmss(len));
                    }
                } catch (Throwable ignored) { }
            });
            ui.postDelayed(this, 500);
        }
    };

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        try { unregisterReceiver(closeRx); } catch (Exception ignored) { }
        try { unregisterReceiver(sizeRx); } catch (Exception ignored) { }
        getSharedPreferences("video_win", MODE_MULTI_PROCESS).edit().putLong("openAt", 0).apply();
        closeGecko();
        super.onDestroy();
        live--;
    }

    private void closeGecko() {
        if (web != null) { try { web.loadUrl("about:blank"); web.destroy(); } catch (Throwable ignored) { } web = null; }   // stops the sound
    }

    private void show(String t) {
        if (status == null) return;
        status.setText(t == null ? "" : t);
        status.setVisibility(t == null ? android.view.View.GONE : android.view.View.VISIBLE);
    }

    private String asset(String name) {
        try (java.io.InputStream in = getAssets().open(name)) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096]; int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            return o.toString("UTF-8");
        } catch (Exception e) { return ""; }
    }

    @Override public void finish() { closeGecko(); super.finish(); overridePendingTransition(0, 0); }
}
