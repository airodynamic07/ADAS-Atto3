package com.airodynamic.adas;

import android.content.Context;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.Locale;

/**
 * Trip score (Air 2026-12-05): when the car goes into P after a drive of 2 km or more, a short summary covers the
 * right window for 20 s: a score out of 100 (energy use against your usual, smooth driving, regen, steady speed),
 * distance, kWh/100, regen, hard brakes, top speed and the trip's cost. Every summary is kept for History.
 */
final class TripScore {
    static final class Result {
        long start, end; double km, kwh100, usual, regenPct, smooth, steady, top, cost; int brakes, score;
    }

    /** the trip so far, or null when it is shorter than 2 km */
    static Result compute(Context c) {
        TripEnergy t = TripEnergy.get(c);
        if (t.km < 2 || t.kwh <= 0) return null;
        Prefs p = new Prefs(c);
        Result r = new Result();
        r.start = t.startedAt; r.end = System.currentTimeMillis(); r.km = t.km;
        r.kwh100 = t.kwh / t.km * 100;
        r.usual = t.myAvg50();
        if (Double.isNaN(r.usual) || r.usual <= 3) r.usual = r.kwh100;
        double gross = t.kwh + t.regenKwh;
        r.regenPct = gross > 0.05 ? t.regenKwh / gross * 100 : 0;
        r.brakes = t.hardBrakes; r.top = t.topSpeed;
        r.cost = t.kwh * p.priceHome();
        List<TripEnergy.Point> pts = t.points();
        int n = 0, braked = 0; double sum = 0, sum2 = 0;
        for (TripEnergy.Point pt : pts) {
            if (Double.isNaN(pt.speed)) continue;
            n++; if (pt.brake >= 1) braked++;
            sum += pt.speed; sum2 += pt.speed * pt.speed;
        }
        double mean = n > 0 ? sum / n : 0, sd = n > 1 ? Math.sqrt(Math.max(0, sum2 / n - mean * mean)) : 0;
        r.smooth = n > 0 ? Math.max(0, 100 - braked * 100.0 / n * 2.5 - r.brakes * 4) : 80;   // fewer slow-downs = smoother
        r.steady = mean > 1 ? Math.max(0, Math.min(100, 100 - sd / mean * 100)) : 80;
        double eff = Math.max(0, Math.min(100, 70 + (r.usual - r.kwh100) / r.usual * 150));     // 10 % better than usual = 85
        double regen = Math.min(100, r.regenPct * 4);                                         // 25 % regen = full marks
        r.score = (int) Math.round(eff * .45 + r.smooth * .25 + regen * .15 + r.steady * .15);
        return r;
    }

    static void save(Context c, Result r) {
        try {
            android.content.SharedPreferences s = c.getSharedPreferences("trip_scores", Context.MODE_PRIVATE);
            JSONArray a = new JSONArray(s.getString("list", "[]"));
            a.put(new JSONObject().put("s", r.start).put("e", r.end).put("km", r.km).put("k", r.kwh100).put("sc", r.score).put("c", r.cost));
            while (a.length() > 300) a.remove(0);
            s.edit().putString("list", a.toString()).apply();
        } catch (Exception ignored) { }
    }

    /** the usual score: the average of the last 20 trips (or NaN) */
    static double usualScore(Context c) {
        try {
            JSONArray a = new JSONArray(c.getSharedPreferences("trip_scores", Context.MODE_PRIVATE).getString("list", "[]"));
            double sum = 0; int n = 0;
            for (int i = a.length() - 1; i >= 0 && n < 20; i--, n++) sum += a.getJSONObject(i).optInt("sc");
            return n > 0 ? sum / n : Double.NaN;
        } catch (Exception e) { return Double.NaN; }
    }

    /** the summary card, over the given window; closes itself after 20 s or with ✕ */
    static void show(Context c, Theme th, FrameLayout over, Result r) {
        double usual = usualScore(c);
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.round(th.panel, th.accent, 20, c));
        int p = Ui.dp(c, 12); box.setPadding(p, p, p, p);
        box.setClickable(true);
        LinearLayout head = new LinearLayout(c); head.setGravity(Gravity.CENTER_VERTICAL);
        java.text.SimpleDateFormat hm = new java.text.SimpleDateFormat("HH:mm", Locale.US);
        head.addView(Ui.text(c, "🏁 Trip done · " + hm.format(new java.util.Date(r.start)) + " – " + hm.format(new java.util.Date(r.end)), 17, th.text, true), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView x = Ui.text(c, "✕", 18, th.text, true); x.setGravity(Gravity.CENTER); x.setBackground(Ui.round(th.card, th.accent, 20, c));
        head.addView(x, new LinearLayout.LayoutParams(Ui.dp(c, 40), Ui.dp(c, 40)));
        box.addView(head);
        LinearLayout top = new LinearLayout(c); top.setGravity(Gravity.CENTER_VERTICAL); top.setPadding(0, Ui.dp(c, 6), 0, Ui.dp(c, 6));
        LinearLayout sc = new LinearLayout(c); sc.setOrientation(LinearLayout.VERTICAL);
        sc.addView(Ui.text(c, String.valueOf(r.score), 50, r.score >= 80 ? 0xFF2EE59D : r.score >= 60 ? 0xFFFFB020 : 0xFFFF5A5A, true));
        sc.addView(Ui.text(c, "score" + (Double.isNaN(usual) ? "" : " · your usual " + Math.round(usual)), 12, th.muted, false));
        top.addView(sc, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout bars = new LinearLayout(c); bars.setOrientation(LinearLayout.VERTICAL); bars.setPadding(Ui.dp(c, 16), 0, 0, 0);
        bar(c, th, bars, "Smooth driving", r.smooth, 0xFF4DA3FF);
        bar(c, th, bars, "Regen used", Math.min(100, r.regenPct * 4), 0xFF2EE59D);
        bar(c, th, bars, "Steady speed", r.steady, 0xFFFFB020);
        top.addView(bars, new LinearLayout.LayoutParams(0, -2, 1f));
        box.addView(top);
        LinearLayout tiles = new LinearLayout(c);
        double better = (r.usual - r.kwh100) / r.usual * 100;
        tile(c, th, tiles, "Distance", String.format(Locale.US, "%.1f km", r.km), th.text, null);
        tile(c, th, tiles, "kWh/100 km", String.format(Locale.US, "%.1f", r.kwh100), 0xFFFFB020,
                String.format(Locale.US, "usual %.1f · %d %% %s", r.usual, Math.round(Math.abs(better)), better >= 0 ? "better" : "more"));
        tile(c, th, tiles, "Regen", Math.round(r.regenPct) + " %", 0xFF2EE59D, null);
        box.addView(tiles);
        LinearLayout tiles2 = new LinearLayout(c);
        tile(c, th, tiles2, "Hard brakes", String.valueOf(r.brakes), th.text, null);
        tile(c, th, tiles2, "Top speed", Math.round(r.top) + " km/h", th.text, null);
        tile(c, th, tiles2, "Cost of this trip", String.format(Locale.US, "฿ %.0f", r.cost), 0xFF4DA3FF, null);
        box.addView(tiles2);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -1);
        over.addView(box, lp);
        Runnable close = () -> { if (box.getParent() != null) ((android.view.ViewGroup) box.getParent()).removeView(box); };
        x.setOnClickListener(v -> close.run());
        box.postDelayed(close, 20_000);
    }

    private static void bar(Context c, Theme th, LinearLayout into, String label, double v, int col) {
        into.addView(Ui.text(c, label, 12, th.text, false));
        FrameLayout track = new FrameLayout(c); track.setBackground(Ui.round(0xFF12233F, 0, 5, c));
        android.view.View fill = new android.view.View(c); fill.setBackground(Ui.round(col, 0, 5, c));
        track.addView(fill, new FrameLayout.LayoutParams(0, -1));
        track.post(() -> { FrameLayout.LayoutParams l = (FrameLayout.LayoutParams) fill.getLayoutParams(); l.width = (int) (track.getWidth() * Math.max(0, Math.min(100, v)) / 100); fill.setLayoutParams(l); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Ui.dp(c, 8)); lp.bottomMargin = Ui.dp(c, 5);
        into.addView(track, lp);
    }

    private static void tile(Context c, Theme th, LinearLayout into, String label, String value, int col, String sub) {
        LinearLayout t = new LinearLayout(c); t.setOrientation(LinearLayout.VERTICAL);
        t.setBackground(Ui.round(th.card, th.line, 12, c));
        int p = Ui.dp(c, 8); t.setPadding(p, p / 2, p, p / 2);
        t.addView(Ui.text(c, label, 11, th.muted, false));
        t.addView(Ui.text(c, value, 20, col, true));
        if (sub != null) t.addView(Ui.text(c, sub, 10, th.muted, false));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f); lp.setMargins(Ui.dp(c, 3), Ui.dp(c, 4), Ui.dp(c, 3), 0);
        into.addView(t, lp);
    }
}
