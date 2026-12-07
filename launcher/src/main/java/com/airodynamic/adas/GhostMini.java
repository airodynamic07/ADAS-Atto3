package com.airodynamic.adas;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Ghost Race "super-small" (Air 2026-12-05): while Ghost Race is hidden behind another app (Netflix, YouTube, Google Maps
 * full screen) a small bar stays on top of everything: REC + time, the ETA bar, and the next turn from 500 m before it.
 * ⤢ brings Ghost Race back. It can be dragged and remembers where. Runs in Ghost Race's own process.
 *
 * Also records the GPS meanwhile (the car's browser gets none while hidden), handed back to Ghost Race in order when it
 * shows again, so the trip has no straight-line jump.
 */
final class GhostMini {
    private final android.app.Activity act;
    private final WindowManager wm;
    private final SharedPreferences store;
    private LinearLayout root, turnCard;
    private TextView rec, eta, turnArrow, turnDist, turnMsg;
    private WindowManager.LayoutParams lp;
    private final List<double[]> fixes = new ArrayList<>();
    private LocationManager lm;
    private final LocationListener gps = new LocationListener() {
        @Override public void onLocationChanged(Location l) {
            if (lastLoc != null && l.getAccuracy() < 50) { float d = lastLoc.distanceTo(l); if (d < 200) movedM += d; }
            lastLoc = l;
            lastFixAt = android.os.SystemClock.elapsedRealtime();
            // the time on the phone's clock (as the page's own fixes), not the satellites' clock: the head unit's
            // clock can be off, and fixes that look older than the last one are thrown away by the page
            long epoch = System.currentTimeMillis();
            try { epoch -= (android.os.SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos()) / 1000000L; } catch (Throwable ignored) { }
            synchronized (fixes) {
                if (fixes.size() > 20000) fixes.remove(0);
                fixes.add(new double[]{epoch, l.getLatitude(), l.getLongitude(), l.hasSpeed() ? l.getSpeed() : -1, l.hasBearing() ? l.getBearing() : -1, l.hasAccuracy() ? l.getAccuracy() : 20});
            }
        }
        @Override public void onStatusChanged(String p, int s, Bundle b) { }
        @Override public void onProviderEnabled(String p) { }
        @Override public void onProviderDisabled(String p) { }
    };

    // (Air 2026-12-06: "the bar never moves while Netflix is on") the hidden page hardly runs, so the bar keeps itself
    // going: the REC time ticks here, and km / ETA / turn distance count down with the distance the car really drove
    private Location lastLoc;
    private volatile double movedM;
    private int baseRec; private long baseT, baseAt; private double baseEta = -1, baseKm = -1, baseTurnD = -1;
    private String baseTurnMsg = "", baseTurnShape = "";
    private final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable tick = new Runnable() { @Override public void run() { if (root == null) return; draw(); h.postDelayed(this, 1000); } };

    /** the fixes logged since the last call (sent to the page while hidden, in order) */
    List<double[]> drain() { synchronized (fixes) { List<double[]> out = new ArrayList<>(fixes); fixes.clear(); return out; } }

    GhostMini(android.app.Activity a) {
        act = a;
        wm = (WindowManager) a.getSystemService(Context.WINDOW_SERVICE);
        store = a.getSharedPreferences("ghost_mini", Context.MODE_PRIVATE);
    }

    boolean shown() { return root != null; }

    volatile long lastFixAt;
    /** no GPS fix for 15 s (shown on the bar, so a gap can be seen as it happens) */
    private boolean gpsLost() { return lastFixAt == 0 || android.os.SystemClock.elapsedRealtime() - lastFixAt > 15000; }
    /** (2026-12-06: the drive line still cut corners) the car's GPS is logged here the whole time Ghost Race is open
     *  and handed to the page every second, so the trip never depends on the browser's own location */
    @SuppressLint("MissingPermission")
    void startGps() {
        if (lm != null) return;
        GhostKeep.start(act);   // stays a foreground app: GPS every second, not a few times an hour
        try {
            lm = (LocationManager) act.getSystemService(Context.LOCATION_SERVICE);
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, gps, android.os.Looper.getMainLooper());
        } catch (Throwable ignored) { lm = null; }
    }
    void stopGps() {
        try { if (lm != null) lm.removeUpdates(gps); } catch (Throwable ignored) { }
        lm = null;
        GhostKeep.stop(act);
    }

    /** Ghost Race went behind another app: show the bar */
    void show() {
        startGps();
        if (root != null || !AiChat.overlayAllowed(act)) return;
        Context c = act;
        root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        turnCard = new LinearLayout(c);
        turnCard.setGravity(Gravity.CENTER_VERTICAL);
        turnCard.setBackground(Ui.round(0xF5071226, 0xFF2EE59D, 18, c));
        int p = Ui.dp(c, 10);
        turnCard.setPadding(p + 4, p / 2, p + 6, p / 2);
        turnArrow = Ui.text(c, "↱", 34, 0xFF2EE59D, true);
        turnCard.addView(turnArrow);
        LinearLayout tt = new LinearLayout(c); tt.setOrientation(LinearLayout.VERTICAL); tt.setPadding(Ui.dp(c, 10), 0, 0, 0);
        turnDist = Ui.text(c, "", 24, 0xFFFFFFFF, true); tt.addView(turnDist);
        turnMsg = Ui.text(c, "", 12, 0xFF8FA0BD, false); turnMsg.setMaxWidth(Ui.dp(c, 260)); turnMsg.setSingleLine(true); tt.addView(turnMsg);
        turnCard.addView(tt);
        turnCard.setVisibility(View.GONE);
        LinearLayout.LayoutParams tcl = new LinearLayout.LayoutParams(-2, -2); tcl.bottomMargin = Ui.dp(c, 6);
        root.addView(turnCard, tcl);
        LinearLayout pill = new LinearLayout(c);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(Ui.round(0xF0071226, 0xFF4DA3FF, 24, c));
        pill.setPadding(Ui.dp(c, 12), Ui.dp(c, 5), Ui.dp(c, 6), Ui.dp(c, 5));
        rec = Ui.text(c, "Ghost Race", 15, 0xFFEAF1FF, true);
        pill.addView(rec);
        eta = Ui.text(c, "", 15, 0xFFEAF1FF, true);
        eta.setPadding(Ui.dp(c, 12), 0, Ui.dp(c, 8), 0);
        pill.addView(eta);
        TextView big = Ui.text(c, "⤢", 18, 0xFFEAF1FF, true);
        big.setGravity(Gravity.CENTER);
        big.setBackground(Ui.round(0xFF0A1A33, 0xFF4DA3FF, 18, c));
        big.setOnClickListener(v -> act.startActivity(new android.content.Intent(act, GhostActivity.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)));
        pill.addView(big, new LinearLayout.LayoutParams(Ui.dp(c, 38), Ui.dp(c, 38)));
        root.addView(pill, new LinearLayout.LayoutParams(-2, -2));
        // drag anywhere on the bar; remembered
        final float[] down = new float[4];
        pill.setOnTouchListener((v, e) -> {
            if (lp == null) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: down[0] = e.getRawX(); down[1] = e.getRawY(); down[2] = lp.x; down[3] = lp.y; return true;
                case MotionEvent.ACTION_MOVE:
                    lp.x = (int) (down[2] + e.getRawX() - down[0]); lp.y = (int) (down[3] + e.getRawY() - down[1]);
                    try { wm.updateViewLayout(root, lp); } catch (Throwable ignored) { }
                    return true;
                case MotionEvent.ACTION_UP:
                    store.edit().putInt("x", lp.x).putInt("y", lp.y).apply();
                    if (Math.abs(e.getRawX() - down[0]) < 12 && Math.abs(e.getRawY() - down[1]) < 12) big.performClick();   // a tap = bring Ghost Race back
                    return true;
            }
            return false;
        });
        @SuppressWarnings("deprecation") int type = WindowManager.LayoutParams.TYPE_PHONE;
        lp = new WindowManager.LayoutParams(-2, -2, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        android.util.DisplayMetrics dm = act.getResources().getDisplayMetrics();
        lp.x = store.getInt("x", Ui.dp(c, 24));
        lp.y = store.getInt("y", dm.heightPixels - Ui.dp(c, 170));
        try { wm.addView(root, lp); } catch (Throwable e) { root = null; }
        h.removeCallbacks(tick); h.postDelayed(tick, 1000);
    }

    /** Ghost Race is back: remove the bar, stop the GPS log; returns the fixes logged meanwhile */
    /** Ghost Race is in front again: the bar goes (the GPS log goes on) */
    void hide() {
        h.removeCallbacks(tick);
        if (root != null) { try { wm.removeView(root); } catch (Throwable ignored) { } root = null; }
    }

    /** "mini?{json}" from the page: {rec 0/1/2, t s, eta s, km m, turn {d, m, s}} */
    void update(String json) {
        try {
            JSONObject o = new JSONObject(json);
            // (2026-12-07: "the bar moves for a while, then stops") the sleeping page keeps sending the same old
            // numbers: those don't reset the bar, it keeps counting down with the distance driven
            JSONObject t0 = o.optJSONObject("turn");
            double km0 = o.optDouble("km", -1), d0 = t0 != null ? t0.optDouble("d", -1) : -1;
            if (baseAt != 0 && o.optInt("rec") == baseRec && Math.abs(km0 - baseKm) < 1 && Math.abs(d0 - baseTurnD) < 1) { draw(); return; }
            baseRec = o.optInt("rec"); baseT = o.optLong("t"); baseAt = System.currentTimeMillis();
            baseEta = o.optDouble("eta", -1); baseKm = o.optDouble("km", -1);
            JSONObject tr = o.optJSONObject("turn");
            baseTurnD = tr != null ? tr.optDouble("d", -1) : -1;
            baseTurnMsg = tr != null ? tr.optString("m") : ""; baseTurnShape = tr != null ? tr.optString("s") : "";
            movedM = 0;
        } catch (Throwable ignored) { }
        draw();
    }

    private void draw() {
        if (root == null || baseAt == 0) return;
        try {
            long t = baseT + (baseRec == 1 ? (System.currentTimeMillis() - baseAt) / 1000 : 0);
            rec.setText(baseRec == 0 ? "Ghost Race" : (baseRec == 1 ? "● REC " : "⏸ ") + String.format(Locale.US, "%d:%02d:%02d", t / 3600, t / 60 % 60, t % 60));
            rec.setTextColor(baseRec == 1 ? 0xFFFF5A5A : 0xFFEAF1FF);
            double km = baseKm >= 0 ? Math.max(0, baseKm - movedM) : -1;
            double e = baseEta >= 0 ? (baseKm > 0 ? baseEta * km / baseKm : Math.max(0, baseEta - (System.currentTimeMillis() - baseAt) / 1000.0)) : -1;
            if (e >= 0) {
                java.util.Calendar cal = java.util.Calendar.getInstance(); cal.add(java.util.Calendar.SECOND, (int) e);
                String arrive = new java.text.SimpleDateFormat("HH:mm", Locale.US).format(cal.getTime());
                long min = Math.round(e / 60);
                eta.setText("🏁 " + (min >= 60 ? (min / 60) + " h " + (min % 60) + " min" : min + " min") + " · " + arrive
                        + (km >= 0 ? " · " + (km >= 1000 ? String.format(Locale.US, "%.1f km", km / 1000) : Math.round(km) + " m") : "")
                        + (gpsLost() ? " · no GPS" : ""));
                eta.setVisibility(View.VISIBLE);
            } else eta.setVisibility(View.GONE);
            double d = baseTurnD >= 0 ? baseTurnD - movedM : -1;
            if (d >= 0 && d <= 500) {
                turnDist.setText(d >= 100 ? Math.round(d / 10) * 10 + " m" : Math.round(d) + " m");
                turnMsg.setText(baseTurnMsg);
                turnArrow.setText(arrow(baseTurnShape));
                turnCard.setVisibility(View.VISIBLE);
            } else turnCard.setVisibility(View.GONE);
        } catch (Throwable ignored) { }
    }

    private static String arrow(String s) {
        switch (s) {
            case "left": case "sharp-left": return "↰";
            case "right": case "sharp-right": return "↱";
            case "slight-left": case "fork-left": return "↖";
            case "slight-right": case "fork-right": return "↗";
            case "uturn": return "↶";
            case "roundabout": return "↻";
            case "arrive": return "🏁";
            default: return "↑";
        }
    }
}
