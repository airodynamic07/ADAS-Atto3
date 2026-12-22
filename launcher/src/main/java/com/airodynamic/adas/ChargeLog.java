package com.airodynamic.adas;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Charging log (Air 2026-12-05): every charge is saved by itself, the battery % going up while parked.
 * Two cases: the head unit stays on while charging (a fast charger, usually), or it is off and the car simply wakes up
 * fuller than it was left (home charging overnight). Home or fast is guessed from how fast the battery filled.
 */
final class ChargeLog implements CarData.Listener {
    static final class Entry {
        long start, end; double soc0, soc1, kwh; boolean fast;
        double cost(Prefs p) { return kwh * (fast ? p.priceFast() : p.priceHome()); }
    }

    private static ChargeLog instance;
    static synchronized ChargeLog get(Context c) {
        if (instance == null) { instance = new ChargeLog(c.getApplicationContext()); CarData.get(c).addListener(instance); }
        return instance;
    }

    private final Context app;
    private final SharedPreferences store;
    private ChargeLog(Context c) { app = c; store = c.getSharedPreferences("charge_log", Context.MODE_PRIVATE); }

    /** fast = filled at more than this many kW on average */
    private static final double FAST_KW = 12;
    private static final double PACK = 60.48;

    // a charge in progress while the head unit is on
    private long sesStart; private double sesSoc0 = Double.NaN, sesKwh0 = Double.NaN, sesSoc1, sesKwh1; private long sesLastRise;

    @Override public synchronized void onCar(CarData.State s) {
        if (s.at == 0 || Double.isNaN(s.socPct)) return;
        long now = s.at;
        // 1) woke up fuller than it was left: charged while the head unit was off
        long lastAt = store.getLong("lastAt", 0);
        double lastSoc = Double.longBitsToDouble(store.getLong("lastSoc", Double.doubleToLongBits(Double.NaN)));
        double lastKwh = Double.longBitsToDouble(store.getLong("lastKwh", Double.doubleToLongBits(Double.NaN)));
        if (lastAt > 0 && now - lastAt > 10 * 60_000L && !Double.isNaN(lastSoc) && s.socPct >= lastSoc + 2 && Double.isNaN(sesSoc0)) {
            double kwh = kwhBetween(lastSoc, s.socPct, lastKwh, s.battLeftKwh, s);
            double hours = (now - lastAt) / 3_600_000.0;
            add(lastAt, now, lastSoc, s.socPct, kwh, kwh / Math.max(.1, hours) > FAST_KW);
        }
        // 2) charging with the head unit on: the % goes up while parked
        boolean still = (Double.isNaN(s.speedKmh) || s.speedKmh < 1) && s.gear >= 0 && s.gear < 2;
        if (still && !Double.isNaN(lastSoc) && s.socPct > lastSoc && now - lastAt < 10 * 60_000L) {
            if (Double.isNaN(sesSoc0)) { sesStart = lastAt; sesSoc0 = lastSoc; sesKwh0 = lastKwh; }
            sesSoc1 = s.socPct; sesKwh1 = s.battLeftKwh; sesLastRise = now;
        }
        if (!Double.isNaN(sesSoc0) && (!still || now - sesLastRise > 15 * 60_000L)) {   // stopped rising, or driving off
            if (sesSoc1 >= sesSoc0 + 1) {
                double kwh = kwhBetween(sesSoc0, sesSoc1, sesKwh0, sesKwh1, s);
                double hours = Math.max(.05, (sesLastRise - sesStart) / 3_600_000.0);
                add(sesStart, sesLastRise, sesSoc0, sesSoc1, kwh, kwh / hours > FAST_KW);
            }
            sesSoc0 = Double.NaN;
        }
        if (now - lastAt > 30_000 || s.socPct != lastSoc) {
            store.edit().putLong("lastAt", now).putLong("lastSoc", Double.doubleToLongBits(s.socPct))
                    .putLong("lastKwh", Double.doubleToLongBits(s.battLeftKwh)).apply();
        }
    }

    private double kwhBetween(double soc0, double soc1, double kwh0, double kwh1, CarData.State s) {
        if (!Double.isNaN(kwh0) && !Double.isNaN(kwh1) && kwh1 > kwh0) return kwh1 - kwh0;
        double health = !Double.isNaN(s.healthPct) ? s.healthPct / 100 : TripEnergy.get(app).health() / 100;
        return (soc1 - soc0) / 100 * PACK * health;
    }

    private void add(long start, long end, double soc0, double soc1, double kwh, boolean fast) {
        try {
            JSONArray a = new JSONArray(store.getString("list", "[]"));
            a.put(new JSONObject().put("s", start).put("e", end).put("a", soc0).put("b", soc1).put("k", kwh).put("f", fast));
            while (a.length() > 400) a.remove(0);
            store.edit().putString("list", a.toString()).apply();
        } catch (Exception ignored) { }
    }

    /** (Air 2026-12-22) the price of the energy in the battery now: the last charge's (fast or home, guessed from how
     *  fast it filled); home when no charge is saved yet */
    static double priceNow(Context c) {
        Prefs p = new Prefs(c);
        List<Entry> a = get(c).all();
        return !a.isEmpty() && a.get(0).fast ? p.priceFast() : p.priceHome();
    }
    static boolean lastWasFast(Context c) { List<Entry> a = get(c).all(); return !a.isEmpty() && a.get(0).fast; }

    /** newest first */
    synchronized List<Entry> all() {
        List<Entry> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(store.getString("list", "[]"));
            for (int i = a.length() - 1; i >= 0; i--) {
                JSONObject o = a.getJSONObject(i);
                Entry e = new Entry();
                e.start = o.optLong("s"); e.end = o.optLong("e"); e.soc0 = o.optDouble("a"); e.soc1 = o.optDouble("b");
                e.kwh = o.optDouble("k"); e.fast = o.optBoolean("f");
                out.add(e);
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** ฿ spent on charging in a month (yyyy-MM), or -1 when there is no charge saved for it */
    synchronized double monthCost(String month, Prefs p) {
        double c = 0; boolean any = false;
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US);
        for (Entry e : all()) if (f.format(new java.util.Date(e.end)).equals(month)) { c += e.cost(p); any = true; }
        return any ? c : -1;
    }
    synchronized double monthKwh(String month) {
        double k = 0;
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US);
        for (Entry e : all()) if (f.format(new java.util.Date(e.end)).equals(month)) k += e.kwh;
        return k;
    }
}
