package com.airodynamic.adas;

import android.content.Context;
import android.graphics.PixelFormat;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;

/**
 * Centre-of-screen pop-ups over every app (Air 2026-12-05): Car care due soon (when the car is started, in P) and
 * Battery low (at the levels set in Settings). Warnings only.
 */
final class Popups {
    private static View care, batt;

    private static WindowManager.LayoutParams lp(Context c) {
        @SuppressWarnings("deprecation") int type = WindowManager.LayoutParams.TYPE_PHONE;
        WindowManager.LayoutParams l = new WindowManager.LayoutParams(Ui.dp(c, 560), WindowManager.LayoutParams.WRAP_CONTENT, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
        l.gravity = Gravity.CENTER;
        return l;
    }
    private static void remove(Context c, View v) { if (v != null) try { ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).removeView(v); } catch (Throwable ignored) { } }

    private static LinearLayout card(Context c, int border, String title, Runnable onClose) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.round(0xFA0A1A33, border, 20, c));
        try { ((android.graphics.drawable.GradientDrawable) box.getBackground()).setStroke(Ui.dp(c, 3), border); } catch (Throwable ignored) { }
        int p = Ui.dp(c, 16); box.setPadding(p, p, p, p);
        LinearLayout head = new LinearLayout(c); head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(c, title, 20, 0xFFEAF1FF, true), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView x = Ui.text(c, "✕", 20, 0xFFEAF1FF, true); x.setGravity(Gravity.CENTER);
        x.setBackground(Ui.round(0xFF071226, border, 22, c));
        x.setOnClickListener(v -> onClose.run());
        head.addView(x, new LinearLayout.LayoutParams(Ui.dp(c, 44), Ui.dp(c, 44)));
        box.addView(head);
        return box;
    }

    // ---------------- Car care, when the car is started ----------------
    static void careOnStart(Context c) {
        if (care != null || !AiChat.overlayAllowed(c)) return;
        android.content.SharedPreferences s = c.getSharedPreferences("car_care", Context.MODE_PRIVATE);
        if (System.currentTimeMillis() < s.getLong("snoozeUntil", 0)) return;
        List<CarCare.Item> due = new java.util.ArrayList<>();
        for (CarCare.Item it : CarCare.items(c)) if (CarCare.due(c, it)) due.add(it);
        if (due.isEmpty()) return;
        final Context app = c.getApplicationContext();
        LinearLayout box = card(c, 0xFFFFB020, "🔧 Car care is due soon", () -> hideCare(app));
        for (CarCare.Item it : due) {
            LinearLayout row = new LinearLayout(c); row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(Ui.round(0xFF071226, 0xFF22365C, 12, c));
            int p = Ui.dp(c, 10); row.setPadding(p, p, p, p);
            LinearLayout t = new LinearLayout(c); t.setOrientation(LinearLayout.VERTICAL);
            t.addView(Ui.text(c, it.icon + "  " + it.name, 16, 0xFFEAF1FF, true));
            String w = CarCare.when(c, it); String[] parts = w.split(" · ");
            t.addView(Ui.text(c, parts.length > 1 ? parts[1] : "", 12, 0xFF8FA0BD, false));
            row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            long[] l = CarCare.left(c, it);
            String big = l[0] != Long.MAX_VALUE && l[0] <= 500 ? String.format(Locale.US, "%,d km", Math.max(0, l[0])) : l[1] != Long.MAX_VALUE ? "in " + Math.max(0, l[1]) + " days" : String.format(Locale.US, "%,d km", Math.max(0, l[0]));
            row.addView(Ui.text(c, big, 20, 0xFFFFB020, true));
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2); rl.topMargin = Ui.dp(c, 8);
            box.addView(row, rl);
        }
        LinearLayout btns = new LinearLayout(c);
        TextView later = Ui.text(c, "Remind me tomorrow", 15, 0xFFEAF1FF, true); later.setGravity(Gravity.CENTER);
        later.setBackground(Ui.round(0xFF122544, 0xFF2A4F86, 14, c)); later.setPadding(0, Ui.dp(c, 11), 0, Ui.dp(c, 11));
        later.setOnClickListener(v -> { s.edit().putLong("snoozeUntil", System.currentTimeMillis() + 20 * 3_600_000L).apply(); hideCare(app); });
        TextView open = Ui.text(c, "Open Car care ›", 15, 0xFFFFFFFF, true); open.setGravity(Gravity.CENTER);
        open.setBackground(Ui.round(0xFF1F6FEB, 0, 14, c)); open.setPadding(0, Ui.dp(c, 11), 0, Ui.dp(c, 11));
        open.setOnClickListener(v -> {
            hideCare(app);
            c.getSharedPreferences("settings_ui", Context.MODE_PRIVATE).edit().putString("open", "care").apply();
            try { c.startActivity(new android.content.Intent(c, LauncherActivity.class).putExtra(LauncherActivity.VOICE, "settings").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)); } catch (Throwable ignored) { }
        });
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(0, -2, 1f); bl.rightMargin = Ui.dp(c, 8);
        btns.addView(later, bl); btns.addView(open, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams btl = new LinearLayout.LayoutParams(-1, -2); btl.topMargin = Ui.dp(c, 12);
        box.addView(btns, btl);
        try { ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).addView(box, lp(c)); care = box; } catch (Throwable ignored) { }
    }
    static void hideCare(Context c) { remove(c, care); care = null; }

    // ---------------- Battery low ----------------
    private static double lastSoc = Double.NaN;
    private static android.speech.tts.TextToSpeech tts;
    /** every car reading: a warning when the battery % goes below a chosen level (once per level until charged) */
    static void battery(Context c, CarData.State s) {
        if (Double.isNaN(s.socPct)) return;
        Prefs p = new Prefs(c);
        android.content.SharedPreferences st = c.getSharedPreferences("batt_warn", Context.MODE_PRIVATE);
        String warned = st.getString("warned", "");
        // charged: forget the levels warned about that are now well below the battery
        StringBuilder keep = new StringBuilder();
        for (String w : warned.split(",")) try { if (!w.isEmpty() && s.socPct < Integer.parseInt(w) + 5) keep.append(keep.length() > 0 ? "," : "").append(w); } catch (Exception ignored) { }
        if (!keep.toString().equals(warned)) { warned = keep.toString(); st.edit().putString("warned", warned).apply(); }
        if (!Double.isNaN(lastSoc)) {
            for (int lv : p.battLevels()) {
                if (lastSoc >= lv && s.socPct < lv && !("," + warned + ",").contains("," + lv + ",")) {
                    st.edit().putString("warned", warned.isEmpty() ? String.valueOf(lv) : warned + "," + lv).apply();
                    showBattery(c, s, lv, p);
                    break;
                }
            }
        }
        lastSoc = s.socPct;
    }

    private static void showBattery(Context c, CarData.State s, int level, Prefs p) {
        final Context app = c.getApplicationContext();
        double my = RangeGraph.Rec.ownRange(c, s);
        if (p.battBeep()) try {
            android.media.ToneGenerator t = new android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 80);
            t.startTone(android.media.ToneGenerator.TONE_PROP_BEEP2, 400);
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(t::release, 800);
        } catch (Throwable ignored) { }
        if (p.battVoice()) try {
            final String say = "Battery " + Math.round(s.socPct) + " percent" + (Double.isNaN(my) ? "" : ", about " + Math.round(my) + " kilometres left");
            if (tts == null) tts = new android.speech.tts.TextToSpeech(app, st -> { if (st == android.speech.tts.TextToSpeech.SUCCESS) { tts.setLanguage(Locale.US); tts.speak(say, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "batt"); } });
            else tts.speak(say, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "batt");
        } catch (Throwable ignored) { }
        if (!AiChat.overlayAllowed(c)) return;
        hideBattery(app);
        LinearLayout box = card(c, 0xFFFF5A5A, "🔋 Battery low", () -> hideBattery(app));
        LinearLayout tiles = new LinearLayout(c);
        tile(c, tiles, "Battery", Math.round(s.socPct) + " %", 0xFFFF5A5A);
        tile(c, tiles, "My range", Double.isNaN(my) ? "–" : Math.round(my) + " km", 0xFFEAF1FF);
        tile(c, tiles, "Battery left", Double.isNaN(s.battLeftKwh) ? "–" : String.format(Locale.US, "%.1f kWh", s.battLeftKwh), 0xFFEAF1FF);
        box.addView(tiles);
        TextView find = Ui.text(c, "⚡ Find chargers near me (Ghost Race)", 15, 0xFFFFFFFF, true); find.setGravity(Gravity.CENTER);
        find.setBackground(Ui.round(0xFF1F6FEB, 0, 14, c)); find.setPadding(0, Ui.dp(c, 11), 0, Ui.dp(c, 11));
        find.setOnClickListener(v -> {
            hideBattery(app);
            try { c.startActivity(new android.content.Intent(c, LauncherActivity.class).putExtra(LauncherActivity.VOICE, "ghost:chargers").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)); } catch (Throwable ignored) { }
        });
        LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(-1, -2); fl.topMargin = Ui.dp(c, 12);
        box.addView(find, fl);
        try { ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).addView(box, lp(c)); batt = box; } catch (Throwable ignored) { }
        box.postDelayed(() -> hideBattery(app), 15_000);
    }
    static void hideBattery(Context c) { remove(c, batt); batt = null; }

    private static void tile(Context c, LinearLayout into, String label, String value, int col) {
        LinearLayout t = new LinearLayout(c); t.setOrientation(LinearLayout.VERTICAL);
        t.setBackground(Ui.round(0xFF071226, 0xFF22365C, 12, c));
        int p = Ui.dp(c, 10); t.setPadding(p, p / 2, p, p / 2);
        t.addView(Ui.text(c, label, 12, 0xFF8FA0BD, false));
        t.addView(Ui.text(c, value, 26, col, true));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f); lp.setMargins(Ui.dp(c, 3), Ui.dp(c, 10), Ui.dp(c, 3), 0);
        into.addView(t, lp);
    }
}
