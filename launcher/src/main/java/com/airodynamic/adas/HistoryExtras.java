package com.airodynamic.adas;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** The History window's Charging and Monthly report tabs (Air 2026-12-05). */
final class HistoryExtras {
    private static final String[] MON = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};
    private static final String[] MONTHS = {"January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"};

    // ---------------- Charging ----------------
    static void charging(Context c, Theme th, LinearLayout list) {
        Prefs p = new Prefs(c);
        List<ChargeLog.Entry> all = ChargeLog.get(c).all();
        String month = new java.text.SimpleDateFormat("yyyy-MM", Locale.US).format(new java.util.Date());
        list.addView(row(c, th, new String[]{"Date", "Battery", "Added", "Time", "Cost"}, th.muted, false, 11));
        if (all.isEmpty()) {
            TextView t = Ui.text(c, "No charge saved yet: the next time the battery goes up while parked, it shows here by itself.", 13, th.muted, false);
            int pd = Ui.dp(c, 10); t.setPadding(pd, pd, pd, pd); list.addView(t);
        }
        java.text.SimpleDateFormat dm = new java.text.SimpleDateFormat("d MMM", Locale.US);
        double monthKwh = 0, monthCost = 0; int shown = 0;
        for (ChargeLog.Entry e : all) {
            boolean thisMonth = new java.text.SimpleDateFormat("yyyy-MM", Locale.US).format(new java.util.Date(e.end)).equals(month);
            if (thisMonth) { monthKwh += e.kwh; monthCost += e.cost(p); }
            if (shown++ >= 60) continue;
            long min = Math.max(0, (e.end - e.start) / 60000);
            list.addView(row(c, th, new String[]{dm.format(new java.util.Date(e.end)) + " · " + (e.fast ? "fast" : "home"),
                    Math.round(e.soc0) + "→" + Math.round(e.soc1) + " %", String.format(Locale.US, "%.1f kWh", e.kwh),
                    (min / 60) + " h " + String.format(Locale.US, "%02d", min % 60), String.format(Locale.US, "฿ %.0f", e.cost(p))}, th.text, false, 13));
        }
        list.addView(row(c, th, new String[]{"This month so far", "", String.format(Locale.US, "%.1f kWh", monthKwh), "", String.format(Locale.US, "฿ %.0f", monthCost)}, 0xFFFFB020, true, 13));
        // cost per km and savings this month
        double km = 0; for (Map.Entry<String, double[]> d : TripEnergy.get(c).history().entrySet()) if (d.getKey().startsWith(month)) km += d.getValue()[0];
        double kwhUsed = 0; for (Map.Entry<String, double[]> d : TripEnergy.get(c).history().entrySet()) if (d.getKey().startsWith(month)) kwhUsed += d.getValue()[1];
        double cost = monthCost > 0 ? monthCost : kwhUsed * p.priceHome();
        double petrol = km / p.petrolKmL() * p.petrolPrice();
        LinearLayout tiles = new LinearLayout(c);
        tile(c, th, tiles, "Cost per km", km > 1 ? String.format(Locale.US, "฿ %.2f", cost / km) : "–", 0xFF4DA3FF);
        tile(c, th, tiles, "Saved vs petrol car", km > 1 ? String.format(Locale.US, "฿ %,.0f", petrol - cost) : "–", 0xFF2EE59D);
        tile(c, th, tiles, "Prices (Settings)", String.format(Locale.US, "home ฿%.1f · fast ฿%.1f", p.priceHome(), p.priceFast()), th.text);
        list.addView(tiles);
        note(c, th, list, "Saved by itself when the battery goes up while parked. Home or fast is guessed from how fast it filled. "
                + String.format(Locale.US, "Petrol car: %.0f km/l at ฿%.0f/l (Settings → Car care).", p.petrolKmL(), p.petrolPrice()));
    }

    // ---------------- Monthly report ----------------
    interface MonthPick { void on(String m); }
    static void monthly(Context c, Theme th, LinearLayout list, String month, MonthPick pick, View shareView) {
        Prefs p = new Prefs(c);
        TreeMap<String, double[]> h = TripEnergy.get(c).history();
        int y = Integer.parseInt(month.substring(0, 4)), m = Integer.parseInt(month.substring(5, 7));
        String prev = m == 1 ? (y - 1) + "-12" : String.format(Locale.US, "%d-%02d", y, m - 1);
        String next = m == 12 ? (y + 1) + "-01" : String.format(Locale.US, "%d-%02d", y, m + 1);
        LinearLayout nav = new LinearLayout(c); nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.addView(Ui.chip(c, "◀ " + MON[(m + 10) % 12], false, th, v -> pick.on(prev)), new LinearLayout.LayoutParams(-2, Ui.dp(c, 40)));
        TextView title = Ui.text(c, MONTHS[m - 1] + " " + y, 18, th.text, true); title.setGravity(Gravity.CENTER);
        nav.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        nav.addView(Ui.chip(c, MON[m % 12] + " ▶", false, th, v -> pick.on(next)), new LinearLayout.LayoutParams(-2, Ui.dp(c, 40)));
        nav.addView(Ui.chip(c, "Share", false, th, v -> share(c, shareView, month)), new LinearLayout.LayoutParams(-2, Ui.dp(c, 40)));
        list.addView(nav);
        double km = 0, kwh = 0; String bestDay = null, longDay = null; double best = 1e9, longest = 0;
        int days = java.util.Calendar.getInstance().getActualMaximum(java.util.Calendar.DAY_OF_MONTH);
        { java.util.Calendar cal = java.util.Calendar.getInstance(); cal.set(y, m - 1, 1); days = cal.getActualMaximum(java.util.Calendar.DAY_OF_MONTH); }
        double[] perDay = new double[days];
        for (Map.Entry<String, double[]> d : h.entrySet()) {
            if (!d.getKey().startsWith(month)) continue;
            double[] v = d.getValue(); km += v[0]; kwh += v[1];
            int dd = Integer.parseInt(d.getKey().substring(8, 10)); if (dd >= 1 && dd <= days) perDay[dd - 1] = v[0];
            if (v[0] >= 5 && v[1] > 0 && v[1] / v[0] * 100 < best) { best = v[1] / v[0] * 100; bestDay = d.getKey(); }
            if (v[0] > longest) { longest = v[0]; longDay = d.getKey(); }
        }
        if (km < 0.1) { note(c, th, list, "No driving saved for this month."); return; }
        double charged = ChargeLog.get(c).monthCost(month, p);
        double cost = charged >= 0 ? charged : kwh * p.priceHome();
        double petrol = km / p.petrolKmL() * p.petrolPrice();
        LinearLayout t1 = new LinearLayout(c);
        tile(c, th, t1, "Distance", String.format(Locale.US, "%,.0f km", km), th.text);
        tile(c, th, t1, "Energy", String.format(Locale.US, "%.0f kWh · %.1f/100", kwh, kwh / km * 100), 0xFFFFB020);
        tile(c, th, t1, charged >= 0 ? "Cost (charges)" : "Cost (estimated)", String.format(Locale.US, "฿ %,.0f", cost), 0xFF4DA3FF);
        tile(c, th, t1, "Saved vs petrol", String.format(Locale.US, "฿ %,.0f", petrol - cost), 0xFF2EE59D);
        list.addView(t1);
        LinearLayout t2 = new LinearLayout(c);
        tile(c, th, t2, "Best day", bestDay == null ? "–" : Integer.parseInt(bestDay.substring(8)) + " " + MON[m - 1] + String.format(Locale.US, " · %.1f/100", best), th.text);
        tile(c, th, t2, "Longest day", longDay == null ? "–" : Integer.parseInt(longDay.substring(8)) + " " + MON[m - 1] + String.format(Locale.US, " · %.0f km", longest), th.text);
        tile(c, th, t2, "Battery health", Math.round(TripEnergy.get(c).health()) + " %", 0xFF2EE59D);
        list.addView(t2);
        TextView l = Ui.text(c, "km per day", 12, th.muted, false); l.setPadding(Ui.dp(c, 8), Ui.dp(c, 8), 0, 0); list.addView(l);
        list.addView(new DayBars(c, perDay, th.accent, 0xFFFFB020), new LinearLayout.LayoutParams(-1, Ui.dp(c, 80)));
    }

    /** km per day as small bars, the longest day in orange */
    private static final class DayBars extends View {
        private final double[] v; private final int col, hi; private final android.graphics.Paint pt = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        DayBars(Context c, double[] v, int col, int hi) { super(c); this.v = v; this.col = col; this.hi = hi; }
        @Override protected void onDraw(android.graphics.Canvas cv) {
            double max = 1; int mi = 0; for (int i = 0; i < v.length; i++) if (v[i] > max) { max = v[i]; mi = i; }
            float w = getWidth(), h = getHeight(), bw = w / v.length;
            for (int i = 0; i < v.length; i++) {
                if (v[i] <= 0) continue;
                float bh = (float) (v[i] / max * (h - 6));
                pt.setColor(i == mi ? hi : col);
                cv.drawRoundRect(i * bw + bw * .15f, h - bh, (i + 1) * bw - bw * .15f, h, 4, 4, pt);
            }
        }
    }

    /** saves the window as a picture in Photos (Pictures/NATEE) and offers to share it */
    private static void share(Context c, View v, String month) {
        try {
            android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(v.getWidth(), v.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
            v.draw(new android.graphics.Canvas(b));
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "NATEE-report-" + month + ".png");
            cv.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png");
            cv.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/NATEE");
            android.net.Uri uri = c.getContentResolver().insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new IllegalStateException("no picture folder");
            try (java.io.OutputStream o = c.getContentResolver().openOutputStream(uri)) { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o); }
            android.widget.Toast.makeText(c, "Saved in Photos → Pictures/NATEE", android.widget.Toast.LENGTH_LONG).show();
            android.content.Intent s = new android.content.Intent(android.content.Intent.ACTION_SEND).setType("image/png").putExtra(android.content.Intent.EXTRA_STREAM, uri)
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            c.startActivity(android.content.Intent.createChooser(s, "Share the report").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable e) {
            android.widget.Toast.makeText(c, "Couldn't save the picture (" + e.getClass().getSimpleName() + ")", android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private static LinearLayout row(Context c, Theme th, String[] cells, int color, boolean bold, float size) {
        float[] w = {1.4f, 1f, 1f, .9f, .8f};
        LinearLayout r = new LinearLayout(c); r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(c, 10), Ui.dp(c, 5), Ui.dp(c, 10), Ui.dp(c, 5));
        for (int i = 0; i < cells.length; i++) {
            TextView t = Ui.text(c, cells[i], size, color, bold); t.setSingleLine(true);
            t.setGravity(i == 0 ? Gravity.START : Gravity.END);
            r.addView(t, new LinearLayout.LayoutParams(0, -2, w[i]));
        }
        return r;
    }
    private static void tile(Context c, Theme th, LinearLayout into, String label, String value, int col) {
        LinearLayout t = new LinearLayout(c); t.setOrientation(LinearLayout.VERTICAL);
        t.setBackground(Ui.round(th.card, th.line, 12, c));
        int p = Ui.dp(c, 8); t.setPadding(p, p / 2, p, p / 2);
        t.addView(Ui.text(c, label, 11, th.muted, false));
        TextView v = Ui.text(c, value, 16, col, true); v.setMaxLines(2); t.addView(v);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f); lp.setMargins(Ui.dp(c, 3), Ui.dp(c, 6), Ui.dp(c, 3), 0);
        into.addView(t, lp);
    }
    private static void note(Context c, Theme th, LinearLayout list, String s) {
        TextView t = Ui.text(c, s, 12, th.muted, false); int p = Ui.dp(c, 10); t.setPadding(p, p, p, p); list.addView(t);
    }
}
