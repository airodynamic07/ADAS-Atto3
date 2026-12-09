package com.airodynamic.adas;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;

/**
 * (Air 2026-12-09: "the time bar for Netflix on the launcher is missing") Netflix / YouTube's own small
 * picture-in-picture window has no time bar of its own, so when the launcher makes it big this bar floats over the
 * bottom of the video: ⏪ 10 s · ⏯ · 10 s ⏩, the time, and a slider to drag. (Air 2026-12-09) the video fills the
 * whole box; the bar hides after 5 s and a tap on the screen brings it back for 5 s. It reads and moves the video through the app's media controls (the same access as Now playing).
 * It goes by itself when the small window closes or is made small again.
 */
final class PipBar {
    static final int HEIGHT_DP = 48;
    private static PipBar on;

    private final Context c;
    private final WindowManager wm;
    private final Handler h = new Handler(Looper.getMainLooper());
    private LinearLayout root;
    private SeekBar seek;
    private TextView pos, len, msg;
    private Button play;
    private String pkg;
    private boolean dragging;
    private long durMs;
    private int ticks;
    static final long SHOW_MS = 5000;
    private long hideAt;
    /** a 1-pixel window that only hears that the screen was touched somewhere (it never takes the touch) */
    private android.view.View watch;
    private void wake() {
        hideAt = SystemClock.uptimeMillis() + SHOW_MS;
        vis(true);
    }
    /** show / hide the bar; hidden it lets every touch through to the video (no invisible box left behind) */
    private void vis(boolean on) {
        if (root == null || (root.getVisibility() == android.view.View.VISIBLE) == on) return;
        root.setVisibility(on ? android.view.View.VISIBLE : android.view.View.INVISIBLE);
        try {
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) root.getLayoutParams();
            if (on) lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE; else lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            wm.updateViewLayout(root, lp);
        } catch (Throwable ignored) { }
    }

    private PipBar(Context c) {
        this.c = c.getApplicationContext();
        wm = (WindowManager) this.c.getSystemService(Context.WINDOW_SERVICE);
    }

    /** show the bar at {x, y, w, h} for the app in the small window (pkg may be null: any playing video app) */
    static void show(Context c, int x, int y, int w, int h, String pkg, Theme th) {
        if (on == null) on = new PipBar(c);
        on.open(x, y, w, h, pkg, th);
    }

    static void hide() { if (on != null) on.close(); }

    private void open(int x, int y, int w, int hgt, String app, Theme th) {
        pkg = app;
        if (root == null) {
            root = new LinearLayout(c);
            root.setGravity(Gravity.CENTER_VERTICAL);
            root.setBackground(Ui.round(0xE6000000, th.line, 12, c));
            root.setPadding(Ui.dp(c, 6), 0, Ui.dp(c, 10), 0);
            Button back = small("⏪", v -> skip(-10_000), th);
            play = small("⏯", v -> playPause(), th);
            Button fwd = small("⏩", v -> skip(10_000), th);
            root.addView(back); root.addView(play); root.addView(fwd);
            pos = Ui.text(c, "0:00", 13, Color.WHITE, false);
            pos.setPadding(Ui.dp(c, 8), 0, 0, 0);
            root.addView(pos);
            seek = new SeekBar(c);
            seek.setMax(1000);
            seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar s, int v, boolean user) { if (user && durMs > 0) pos.setText(mmss(durMs * v / 1000)); }
                @Override public void onStartTrackingTouch(SeekBar s) { dragging = true; }
                @Override public void onStopTrackingTouch(SeekBar s) {
                    dragging = false;
                    MediaController mc = controller();
                    if (mc != null && durMs > 0) try { mc.getTransportControls().seekTo(durMs * s.getProgress() / 1000); } catch (Throwable ignored) { }
                }
            });
            root.addView(seek, new LinearLayout.LayoutParams(0, Ui.dp(c, 40), 1f));
            len = Ui.text(c, "0:00", 13, Color.WHITE, false);
            root.addView(len);
            msg = Ui.text(c, "", 12, 0xFF8FA0BD, false);
            msg.setVisibility(android.view.View.GONE);
            root.addView(msg);
            @SuppressWarnings("deprecation") int type = WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, hgt, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = x; lp.y = y;
            try { wm.addView(root, lp); } catch (Throwable e) { root = null; return; }
            // touching the bar keeps it up
            root.setOnTouchListener((v, e) -> { wake(); return false; });
            for (int k = 0; k < root.getChildCount(); k++) root.getChildAt(k).setOnTouchListener((v, e) -> { wake(); return false; });
        }
        if (watch == null) {
            watch = new android.view.View(c);
            watch.setOnTouchListener((v, e) -> { if (e.getAction() == android.view.MotionEvent.ACTION_OUTSIDE) h.post(this::wake); return false; });
            @SuppressWarnings("deprecation") int type = WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams wl = new WindowManager.LayoutParams(1, 1, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            wl.gravity = Gravity.TOP | Gravity.START;
            wl.x = 0; wl.y = 0;
            try { wm.addView(watch, wl); } catch (Throwable e) { watch = null; }
        } else {
            try {
                WindowManager.LayoutParams lp = (WindowManager.LayoutParams) root.getLayoutParams();
                lp.x = x; lp.y = y; lp.width = w; lp.height = hgt;
                wm.updateViewLayout(root, lp);
            } catch (Throwable ignored) { }
        }
        ticks = 0;
        wake();
        h.removeCallbacks(tick);
        h.post(tick);
    }

    private void close() {
        h.removeCallbacks(tick);
        if (root != null) { try { wm.removeView(root); } catch (Throwable ignored) { } root = null; }
        if (watch != null) { try { wm.removeView(watch); } catch (Throwable ignored) { } watch = null; }
    }

    private Button small(String s, android.view.View.OnClickListener l, Theme th) {
        Button b = Ui.chip(c, s, false, th, l);
        b.setPadding(0, 0, 0, 0);
        b.setTextSize(16);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.dp(c, 44), Ui.dp(c, 38));
        p.rightMargin = Ui.dp(c, 4);
        b.setLayoutParams(p);
        return b;
    }

    /** the video app's media controls: the one in the small window if known, else whatever is playing */
    private MediaController controller() {
        try {
            MediaSessionManager m = (MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE);
            List<MediaController> list = m.getActiveSessions(NowPlaying.component(c));
            if (pkg != null) for (MediaController mc : list) if (pkg.equals(mc.getPackageName())) return mc;
            for (MediaController mc : list) {
                String p = mc.getPackageName();
                if (p.contains("netflix") || p.contains("youtube")) return mc;
            }
            return pkg == null ? NowPlaying.active(c) : null;
        } catch (Throwable e) { return null; }   // Now playing (notification access) not allowed yet
    }

    /** the video's position now, in ms (-1 = unknown) */
    private static long now(PlaybackState st) {
        if (st == null || st.getPosition() < 0) return -1;
        long p = st.getPosition();
        if (st.getState() == PlaybackState.STATE_PLAYING && st.getLastPositionUpdateTime() > 0)
            p += (long) ((SystemClock.elapsedRealtime() - st.getLastPositionUpdateTime()) * st.getPlaybackSpeed());
        return p;
    }

    private void skip(long ms) {
        MediaController mc = controller();
        if (mc == null) return;
        try {
            long p = now(mc.getPlaybackState());
            if (p >= 0) mc.getTransportControls().seekTo(Math.max(0, durMs > 0 ? Math.min(durMs, p + ms) : p + ms));
            else if (ms < 0) mc.getTransportControls().rewind(); else mc.getTransportControls().fastForward();
        } catch (Throwable ignored) { }
    }

    private void playPause() {
        MediaController mc = controller();
        if (mc == null) return;
        try {
            PlaybackState st = mc.getPlaybackState();
            if (st != null && st.getState() == PlaybackState.STATE_PLAYING) mc.getTransportControls().pause();
            else mc.getTransportControls().play();
        } catch (Throwable ignored) { }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (root == null) return;
            // hidden after 5 s (not while dragging); the 5 s check below goes on
            if (!dragging && SystemClock.uptimeMillis() > hideAt ) vis(false);
            MediaController mc = controller();
            PlaybackState st = mc == null ? null : mc.getPlaybackState();
            MediaMetadata md = mc == null ? null : mc.getMetadata();
            long d = md == null ? 0 : md.getLong(MediaMetadata.METADATA_KEY_DURATION);
            long p = now(st);
            if (d > 0) durMs = d;
            boolean timed = durMs > 0 && p >= 0;
            seek.setVisibility(timed ? android.view.View.VISIBLE : android.view.View.GONE);
            pos.setVisibility(timed ? android.view.View.VISIBLE : android.view.View.GONE);
            len.setVisibility(timed ? android.view.View.VISIBLE : android.view.View.GONE);
            msg.setVisibility(timed ? android.view.View.GONE : android.view.View.VISIBLE);
            if (timed) {
                if (!dragging) { seek.setProgress((int) Math.min(1000, p * 1000 / durMs)); pos.setText(mmss(p)); }
                len.setText(mmss(durMs));
            } else {
                msg.setText(mc == null ? (NowPlaying.allowed(c) ? "  The video app gives no controls" : "  Allow Now playing (notification access) for the time bar")
                        : "  The video app gives no time: ⏪ ⏩ still work");
            }
            play.setText(st != null && st.getState() == PlaybackState.STATE_PLAYING ? "⏸" : "▶");
            // every 5 s: is the small window still big on the screen? if not, the bar goes
            if (++ticks % 5 == 0) {
                final Context ctx = c;
                new Thread(() -> {
                    boolean still;
                    try { still = LauncherActivity.pipStillBig(Updater.adbShell(ctx, "am stack list")); }
                    catch (Throwable e) { still = true; }   // ADB busy: keep it
                    if (!still) h.post(PipBar.this::close);
                }, "natee-pipbar").start();
            }
            h.postDelayed(this, 1000);
        }
    };

    private static String mmss(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }
}
