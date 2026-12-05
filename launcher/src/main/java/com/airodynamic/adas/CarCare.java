package com.airodynamic.adas;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Car care reminders (Air 2026-12-05): each one counts from when it was last done, by km and/or months. Due soon =
 * 500 km or 14 days left. A small orange dot on ⚙ and one short message when parking, never while driving.
 */
final class CarCare {
    static final class Item {
        final String id, icon, name; final int everyKm, everyMonths; final boolean custom;
        Item(String id, String icon, String name, int km, int months, boolean custom) { this.id = id; this.icon = icon; this.name = name; everyKm = km; everyMonths = months; this.custom = custom; }
    }
    private static final Item[] BUILT_IN = {
            new Item("tyres", "🛞", "Tyre rotation", 10000, 0, false),
            new Item("cabin", "🌬️", "Cabin air filter", 20000, 12, false),
            new Item("ac", "❄️", "Clean the A/C system", 20000, 12, false),   // (Air 2026-12-05) "remind to clean the A/C too"
            new Item("battery12", "🔋", "12 V battery check", 0, 6, false),
            new Item("wipers", "🧽", "Wiper blades", 0, 12, false),
            new Item("service", "🛠️", "BYD service", 20000, 12, false),
    };

    private static SharedPreferences store(Context c) { return c.getSharedPreferences("car_care", Context.MODE_PRIVATE); }

    /** the car's odometer, else all km the launcher has counted */
    static double km(Context c) {
        double o = CarData.get(c).last().odometerKm;
        if (!Double.isNaN(o) && o > 0) return o;
        double sum = 0; for (double[] v : TripEnergy.get(c).history().values()) sum += v[0];
        return sum;
    }

    static List<Item> items(Context c) {
        List<Item> l = new ArrayList<>(java.util.Arrays.asList(BUILT_IN));
        try {
            JSONArray a = new JSONArray(store(c).getString("custom", "[]"));
            for (int i = 0; i < a.length(); i++) { JSONObject o = a.getJSONObject(i); l.add(new Item(o.getString("id"), "🔧", o.getString("n"), o.optInt("km"), o.optInt("m"), true)); }
        } catch (Exception ignored) { }
        return l;
    }

    /** {km left (or MAX), days left (or MAX)}; the first time an item is seen it starts counting from now */
    static long[] left(Context c, Item it) {
        SharedPreferences s = store(c);
        double nowKm = km(c); long now = System.currentTimeMillis();
        if (!s.contains(it.id + "_at")) s.edit().putLong(it.id + "_at", now).putFloat(it.id + "_km", (float) nowKm).apply();
        double doneKm = s.getFloat(it.id + "_km", (float) nowKm); long doneAt = s.getLong(it.id + "_at", now);
        int every = everyKm(c, it), months = everyMonths(c, it);
        double dueKm = s.getFloat(it.id + "_dueKm", -1);
        long dueAt = s.getLong(it.id + "_dueAt", 0);
        // (Air 2026-12-05) a km the driver set: the countdown is just "that km minus the odometer"
        long kmLeft = dueKm > 0 ? Math.round(dueKm - nowKm) : every > 0 ? Math.round(every - (nowKm - doneKm)) : Long.MAX_VALUE;
        long daysLeft = Long.MAX_VALUE;
        if (dueAt > 0) daysLeft = (dueAt - now) / 86_400_000L;
        else if (months > 0) {
            java.util.Calendar cal = java.util.Calendar.getInstance(); cal.setTimeInMillis(doneAt); cal.add(java.util.Calendar.MONTH, months);
            daysLeft = (cal.getTimeInMillis() - now) / 86_400_000L;
        }
        return new long[]{kmLeft, daysLeft};
    }
    static boolean due(Context c, Item it) { long[] l = left(c, it); return l[0] <= 500 || l[1] <= 14; }
    static boolean anyDue(Context c) { for (Item it : items(c)) if (due(c, it)) return true; return false; }
    static int everyKm(Context c, Item it) { int v = store(c).getInt(it.id + "_every", -1); return v >= 0 ? v : it.everyKm; }
    static int everyMonths(Context c, Item it) { int v = store(c).getInt(it.id + "_months", -1); return v >= 0 ? v : it.everyMonths; }
    /** Done ✓: the next one is set from the km it was due at (30,000 + 10,000 = 40,000), or from now */
    static void done(Context c, Item it) {
        SharedPreferences s = store(c);
        double nowKm = km(c), dueKm = s.getFloat(it.id + "_dueKm", -1);
        int every = everyKm(c, it), months = everyMonths(c, it);
        SharedPreferences.Editor e = s.edit().putLong(it.id + "_at", System.currentTimeMillis()).putFloat(it.id + "_km", (float) nowKm);
        if (every > 0) e.putFloat(it.id + "_dueKm", (float) ((dueKm > 0 ? dueKm : nowKm) + every)); else e.remove(it.id + "_dueKm");
        if (months > 0) {
            java.util.Calendar cal = java.util.Calendar.getInstance(); cal.add(java.util.Calendar.MONTH, months);
            e.putLong(it.id + "_dueAt", cal.getTimeInMillis());
        } else e.remove(it.id + "_dueAt");
        e.apply();
    }

    static String when(Context c, Item it) {
        long[] l = left(c, it);
        String km = l[0] == Long.MAX_VALUE ? null : l[0] <= 0 ? "due now (" + (-l[0]) + " km over)" : "in " + String.format(Locale.US, "%,d", l[0]) + " km";
        String d = null;
        if (l[1] != Long.MAX_VALUE) {
            java.util.Calendar cal = java.util.Calendar.getInstance(); cal.add(java.util.Calendar.DAY_OF_YEAR, (int) Math.max(-9999, Math.min(9999, l[1])));
            d = l[1] <= 0 ? "due now" : l[1] <= 31 ? "in " + l[1] + " days" : new java.text.SimpleDateFormat("MMM yyyy", Locale.US).format(cal.getTime());
        }
        int ek = everyKm(c, it), em = everyMonths(c, it);
        String every = (ek > 0 ? String.format(Locale.US, "every %,d km", ek) : "") + (ek > 0 && em > 0 ? " or " : "") + (em > 0 ? em + " months" : "");
        double dueKm = store(c).getFloat(it.id + "_dueKm", -1);
        String at = dueKm > 0 ? String.format(Locale.US, "due at %,d km", Math.round(dueKm)) : null;
        String main = km != null && d != null ? km + " or " + d : km != null ? km : d != null ? d : "not set";
        return main + (at != null ? " · " + at : "") + (every.isEmpty() ? "" : " · " + every);
    }

    /** for the voice assistant: what is due, and what comes next */
    static String summary(Context c) {
        StringBuilder b = new StringBuilder();
        for (Item it : items(c)) b.append(it.name).append(": ").append(when(c, it)).append(due(c, it) ? " (DUE)" : "").append(". ");
        return b.toString();
    }

    /** one short message when parking, at most once a day */
    static void parkCheck(Context c) {
        String today = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date());
        if (today.equals(store(c).getString("toldOn", ""))) return;
        StringBuilder b = new StringBuilder();
        for (Item it : items(c)) if (due(c, it)) b.append(b.length() > 0 ? " · " : "").append(it.name).append(" ").append(when(c, it).split(" · ")[0]);
        if (b.length() == 0) return;
        store(c).edit().putString("toldOn", today).apply();
        android.widget.Toast.makeText(c, "🔧 Car care: " + b, android.widget.Toast.LENGTH_LONG).show();
    }

    /** Settings → 🔧 Car care */
    static void build(Context c, Theme th, LinearLayout into, Runnable redo) {
        for (Item it : items(c)) {
            boolean due = due(c, it);
            LinearLayout row = new LinearLayout(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(c, 10), Ui.dp(c, 6), Ui.dp(c, 6), Ui.dp(c, 6));
            row.setBackground(Ui.round(th.card, due ? 0xFFFFB020 : th.line, 12, c));
            LinearLayout txt = new LinearLayout(c); txt.setOrientation(LinearLayout.VERTICAL);
            txt.addView(Ui.text(c, it.icon + "  " + it.name, 15, th.text, true));
            txt.addView(Ui.text(c, when(c, it), 12, due ? 0xFFFFB020 : th.muted, false));
            row.addView(txt, new LinearLayout.LayoutParams(0, -2, 1f));
            long[] lf = left(c, it);
            String big = lf[0] != Long.MAX_VALUE ? String.format(Locale.US, "%,d km", Math.max(0, lf[0])) : lf[1] != Long.MAX_VALUE ? (lf[1] > 60 ? "in " + (lf[1] / 30) + " months" : "in " + Math.max(0, lf[1]) + " days") : "";
            TextView bigV = Ui.text(c, big + "  ", 18, due ? 0xFFFFB020 : th.text, true);
            row.addView(bigV);
            row.setOnClickListener(v -> setDialog(c, it, redo));   // (2026-12-05) tap: set the km / date
            if (it.id.equals("battery12")) {
                double v = CarData.get(c).last().volt12;
                if (!Double.isNaN(v)) row.addView(Ui.text(c, String.format(Locale.US, "%.1f V  ", v), 13, v >= 12.2 ? 0xFF2EE59D : 0xFFFFB020, true));
            }
            row.addView(Ui.chip(c, "Done ✓", false, th, v -> { done(c, it); redo.run(); }), new LinearLayout.LayoutParams(-2, Ui.dp(c, 40)));
            if (it.custom) row.addView(Ui.chip(c, "✕", false, th, v -> { removeCustom(c, it.id); redo.run(); }), new LinearLayout.LayoutParams(Ui.dp(c, 44), Ui.dp(c, 40)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.bottomMargin = Ui.dp(c, 6);
            into.addView(row, lp);
        }
        TextView add = Ui.text(c, "＋ Add your own reminder", 14, th.muted, true);
        add.setGravity(Gravity.CENTER);
        add.setPadding(0, Ui.dp(c, 10), 0, Ui.dp(c, 10));
        add.setBackground(Ui.round(th.card, th.line, 12, c));
        add.setOnClickListener(v -> addDialog(c, redo));
        into.addView(add, new LinearLayout.LayoutParams(-1, -2));
    }

    private static void addDialog(Context c, Runnable redo) {
        LinearLayout box = new LinearLayout(c); box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(c, 16); box.setPadding(p, p / 2, p, 0);
        android.widget.EditText name = new android.widget.EditText(c); name.setHint("What (e.g. Brake fluid)"); box.addView(name);
        android.widget.EditText km = new android.widget.EditText(c); km.setHint("Every how many km (0 = none)"); km.setInputType(android.text.InputType.TYPE_CLASS_NUMBER); box.addView(km);
        android.widget.EditText mo = new android.widget.EditText(c); mo.setHint("Every how many months (0 = none)"); mo.setInputType(android.text.InputType.TYPE_CLASS_NUMBER); box.addView(mo);
        new android.app.AlertDialog.Builder(c).setTitle("New reminder").setView(box).setPositiveButton("Save", (d, w) -> {
            String n = name.getText().toString().trim();
            int k = parse(km.getText().toString()), m = parse(mo.getText().toString());
            if (n.isEmpty() || (k <= 0 && m <= 0)) return;
            try {
                JSONArray a = new JSONArray(store(c).getString("custom", "[]"));
                a.put(new JSONObject().put("id", "c" + System.currentTimeMillis()).put("n", n).put("km", k).put("m", m));
                store(c).edit().putString("custom", a.toString()).apply();
            } catch (Exception ignored) { }
            redo.run();
        }).setNegativeButton("Cancel", null).show();
    }
    /** set when it is due: odometer km, or km from now; repeat; optional date */
    private static void setDialog(Context c, Item it, Runnable redo) {
        SharedPreferences s = store(c);
        double nowKm = km(c);
        LinearLayout box = new LinearLayout(c); box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(c, 16); box.setPadding(p, p / 2, p, 0);
        box.addView(Ui.text(c, String.format(Locale.US, "Odometer now: %,d km", Math.round(nowKm)), 13, 0xFF8FA0BD, false));
        android.widget.EditText at = new android.widget.EditText(c); at.setHint("Due at (odometer km), e.g. 30000"); at.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        android.widget.EditText in = new android.widget.EditText(c); in.setHint("…or due in (km from now)"); in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        double dueKm = s.getFloat(it.id + "_dueKm", -1);
        if (dueKm > 0) { at.setText(String.valueOf(Math.round(dueKm))); in.setText(String.valueOf(Math.round(dueKm - nowKm))); }
        final boolean[] busy = {false};
        at.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence a, int b, int x, int d) { } public void onTextChanged(CharSequence a, int b, int x, int d) { }
            public void afterTextChanged(android.text.Editable e) { if (busy[0]) return; busy[0] = true; int v = parse(e.toString()); in.setText(v > 0 ? String.valueOf(Math.round(v - nowKm)) : ""); busy[0] = false; }
        });
        in.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence a, int b, int x, int d) { } public void onTextChanged(CharSequence a, int b, int x, int d) { }
            public void afterTextChanged(android.text.Editable e) { if (busy[0]) return; busy[0] = true; int v = parse(e.toString()); at.setText(e.length() > 0 ? String.valueOf(Math.round(nowKm + v)) : ""); busy[0] = false; }
        });
        box.addView(at); box.addView(in);
        final int[] every = {everyKm(c, it)}, months = {everyMonths(c, it)};
        final long[] date = {s.getLong(it.id + "_dueAt", 0)};
        box.addView(Ui.text(c, "After it's done, repeat every", 13, 0xFF8FA0BD, false));
        LinearLayout r1 = new LinearLayout(c);
        int[] kmOpts = {5000, 10000, 20000, 0};
        java.util.List<android.widget.Button> kb = new java.util.ArrayList<>();
        Theme th = new Prefs(c).theme();
        for (int k : kmOpts) {
            android.widget.Button b = Ui.chip(c, k == 0 ? "off" : String.format(Locale.US, "%,d km", k), every[0] == k, th, null);
            kb.add(b); r1.addView(b, new LinearLayout.LayoutParams(0, Ui.dp(c, 40), 1f));
        }
        for (int i = 0; i < kb.size(); i++) { final int k = kmOpts[i]; kb.get(i).setOnClickListener(v -> { every[0] = k; for (int j = 0; j < kb.size(); j++) kb.get(j).setSelected(kmOpts[j] == k); for (int j = 0; j < kb.size(); j++) kb.get(j).setAlpha(kmOpts[j] == k ? 1f : .55f); }); kb.get(i).setAlpha(every[0] == k ? 1f : .55f); }
        box.addView(r1);
        box.addView(Ui.text(c, "Also by date (optional)", 13, 0xFF8FA0BD, false));
        LinearLayout r2 = new LinearLayout(c);
        String[] dn = {"none", "6 months", "12 months", "pick a date"};
        java.util.List<android.widget.Button> db = new java.util.ArrayList<>();
        int sel = date[0] > 0 && months[0] == 0 ? 3 : months[0] == 6 ? 1 : months[0] == 12 ? 2 : 0;
        for (int i = 0; i < 4; i++) { android.widget.Button b = Ui.chip(c, dn[i], i == sel, th, null); b.setAlpha(i == sel ? 1f : .55f); db.add(b); r2.addView(b, new LinearLayout.LayoutParams(0, Ui.dp(c, 40), 1f)); }
        for (int i = 0; i < 4; i++) {
            final int k = i;
            db.get(i).setOnClickListener(v -> {
                for (int j = 0; j < 4; j++) db.get(j).setAlpha(j == k ? 1f : .55f);
                if (k == 0) { months[0] = 0; date[0] = 0; }
                else if (k < 3) { months[0] = k == 1 ? 6 : 12; java.util.Calendar cal = java.util.Calendar.getInstance(); cal.add(java.util.Calendar.MONTH, months[0]); date[0] = cal.getTimeInMillis(); }
                else {
                    java.util.Calendar cal = java.util.Calendar.getInstance();
                    new android.app.DatePickerDialog(c, (dp, y, m, d) -> { java.util.Calendar x = java.util.Calendar.getInstance(); x.set(y, m, d, 9, 0); date[0] = x.getTimeInMillis(); months[0] = 0; },
                            cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH), cal.get(java.util.Calendar.DAY_OF_MONTH)).show();
                }
            });
        }
        box.addView(r2);
        new android.app.AlertDialog.Builder(c).setTitle(it.icon + "  " + it.name).setView(box).setPositiveButton("Save", (d, w) -> {
            SharedPreferences.Editor e = s.edit();
            int v = parse(at.getText().toString());
            if (v > 0) e.putFloat(it.id + "_dueKm", v); else e.remove(it.id + "_dueKm");
            e.putInt(it.id + "_every", every[0]).putInt(it.id + "_months", months[0]);
            if (date[0] > 0) e.putLong(it.id + "_dueAt", date[0]); else e.remove(it.id + "_dueAt");
            if (!s.contains(it.id + "_at")) e.putLong(it.id + "_at", System.currentTimeMillis()).putFloat(it.id + "_km", (float) nowKm);
            e.apply();
            redo.run();
        }).setNegativeButton("Cancel", null).show();
    }

    private static int parse(String s) { try { return Integer.parseInt(s.trim()); } catch (Exception e) { return 0; } }
    private static void removeCustom(Context c, String id) {
        try {
            JSONArray a = new JSONArray(store(c).getString("custom", "[]")), b = new JSONArray();
            for (int i = 0; i < a.length(); i++) if (!a.getJSONObject(i).getString("id").equals(id)) b.put(a.getJSONObject(i));
            store(c).edit().putString("custom", b.toString()).apply();
        } catch (Exception ignored) { }
    }
}
