package com.airodynamic.adas;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Battery cell test (Air 2026-12-23: "I want the information of each cell", without an OBD dongle). READ ONLY.
 *
 * The car's feature numbers are built from the battery's own message: message << 20 | part << 12 | bit, where the
 * first byte is bit 8 (0x446 + bit 48 = STATISTIC_HIGHEST_BATTERY_VOLTAGE). The battery sends every cell in message
 * 0x43D: byte 0 = part (0, 1, 2 …), then three cells of 2 bytes each (12 bits, mV). BYD doesn't list 0x43D for apps,
 * so this asks for it anyway and says plainly whether the car answered.
 */
final class BatteryCells {
    private BatteryCells() {}

    static final int CELLS_MSG = 0x43D, MAX_PARTS = 54;   // 54 parts × 3 = up to 162 cells
    private static final String ST = "statistic.BYDAutoStatisticDevice", BO = "bodywork.BYDAutoBodyworkDevice",
            CH = "charging.BYDAutoChargingDevice", IN = "instrument.BYDAutoInstrumentDevice";
    private static final String[] DEVICES = {ST, BO, CH, IN};

    static int id(int msg, int part, int bit) { return msg << 20 | part << 12 | bit; }
    /** Bit where cell 0, 1 or 2 of a part starts: bytes 1, 3, 5. */
    static int cellBit(int i) { return 16 + 16 * i; }
    /** A believable LFP cell voltage in mV (0xFFF = 4095 means "no cell here"). */
    static boolean cellMv(double v) { return v >= 1500 && v <= 4000; }

    static void show(Context c, Theme th) {
        final TextView t = Ui.text(c, "Reading the battery… (up to a minute)", 14, th.text, false);
        t.setTypeface(Typeface.MONOSPACE);
        int p = Ui.dp(c, 16);
        t.setPadding(p, p, p, p);
        LinearLayout box = new LinearLayout(c);
        box.setBackgroundColor(th.panel);
        box.addView(t, new LinearLayout.LayoutParams(-1, -2));
        ScrollView sv = new ScrollView(c);
        sv.addView(box);
        final boolean[] closed = {false};
        AlertDialog d = new AlertDialog.Builder(c).setTitle("Battery cell test (send a photo to Claude)").setView(sv)
                .setPositiveButton("Close", null).create();
        d.setOnDismissListener(x -> closed[0] = true);
        d.show();
        final Handler ui = new Handler(Looper.getMainLooper());
        final CarData car = CarData.get(c);
        new Thread(() -> {
            String s;
            try { s = run(car, closed); } catch (Throwable e) { s = "The test stopped: " + e; }
            final String out = s;
            ui.post(() -> { if (!closed[0]) t.setText(out); });
        }, "battery-cells").start();
    }

    private static String run(CarData car, boolean[] closed) {
        if (!car.onBydCar()) return "This works only in the car.";
        StringBuilder b = new StringBuilder();
        // 1. the readings BYD lists: they show which way of asking works
        line(b, car, "Number of cells", id(0x43A, 0, 8), BO);
        line(b, car, "Temp. sensors", id(0x43A, 0, 16), BO);
        line(b, car, "Highest cell", id(0x446, 0, 48), ST);
        line(b, car, "Lowest cell", id(0x446, 0, 16), ST);
        line(b, car, "Hottest", id(0x447, 0, 32), ST);
        line(b, car, "Coolest", id(0x447, 0, 16), ST);
        line(b, car, "Average temp.", id(0x447, 0, 56), ST);
        line(b, car, "Battery health", id(0x444, 0, 40), ST);
        line(b, car, "Battery %", id(0x444, 0, 48), ST);
        // 2. not listed: the numbers of the lowest and highest cell
        line(b, car, "Lowest cell no. *", id(0x446, 0, 8), ST);
        line(b, car, "Highest cell no. *", id(0x446, 0, 40), ST);

        // 3. every cell: find a way of asking that answers for the first cells, then use it for all of them
        String dev = null; int way = -1;
        StringBuilder replies = new StringBuilder();
        for (String cls : DEVICES) {
            for (int w = 0; w < CarData.RAW_WAYS && dev == null; w++) {
                if (closed[0]) return "";
                double[] v = new double[3];
                boolean all = true;
                for (int i = 0; i < 3; i++) { v[i] = car.raw(cls, id(CELLS_MSG, 1, cellBit(i)), w); all &= cellMv(v[i]); }
                // the same number for a part that can't exist = the car isn't really answering
                double fake = car.raw(cls, id(CELLS_MSG, 0xFE, cellBit(0)), w);
                if (all && !cellMv(fake)) { dev = cls; way = w; }
                if (w < 2) replies.append(w == 0 ? name(cls) + ": " : " / ").append(num(v[0]));
            }
            replies.append('\n');
        }
        if (dev != null) {
            List<Double> cells = new ArrayList<>();
            for (int part = 0; part < MAX_PARTS && !closed[0]; part++)
                for (int i = 0; i < 3; i++) cells.add(car.raw(dev, id(CELLS_MSG, part, cellBit(i)), way));
            return b + "\n" + cellTable(cells);
        }
        // 4. the car may keep only the newest part under one number: watch it for 20 seconds
        double[] seen = watch(car, closed);
        List<Double> cells = new ArrayList<>();
        int got = 0;
        for (double v : seen) { cells.add(v); if (cellMv(v)) got++; }
        if (got >= 3) return b + "\n" + cellTable(cells);
        return b + "\nEVERY CELL: NO ANSWER from the car screen\n" + replies + "* = not on BYD's list";
    }

    /** Collects 0x43D parts as they pass by. A set counts only if the part number is the same before and after. */
    private static double[] watch(CarData car, boolean[] closed) {
        double[] out = new double[MAX_PARTS * 3];
        java.util.Arrays.fill(out, Double.NaN);
        long end = System.currentTimeMillis() + 20_000L;
        while (System.currentTimeMillis() < end && !closed[0]) {
            boolean any = false;
            for (String cls : DEVICES) {
                double part = car.raw(cls, id(CELLS_MSG, 0, 8), 0);
                if (!(part >= 0 && part < MAX_PARTS)) continue;
                double[] v = new double[3];
                for (int i = 0; i < 3; i++) v[i] = car.raw(cls, id(CELLS_MSG, 0, cellBit(i)), 0);
                if (car.raw(cls, id(CELLS_MSG, 0, 8), 0) != part) continue;
                for (int i = 0; i < 3; i++) if (cellMv(v[i])) { out[(int) part * 3 + i] = v[i]; any = true; }
            }
            try { Thread.sleep(any ? 5 : 100); } catch (InterruptedException e) { break; }
        }
        return out;
    }

    static String cellTable(List<Double> mv) {
        int n = 0, lo = -1, hi = -1;
        StringBuilder t = new StringBuilder();
        for (int i = 0; i < mv.size(); i++) {
            double v = mv.get(i);
            if (!cellMv(v)) continue;
            if (lo < 0 || v < mv.get(lo)) lo = i;
            if (hi < 0 || v > mv.get(hi)) hi = i;
            t.append(String.format(Locale.US, "%3d %.3f", i + 1, v / 1000)).append(++n % 6 == 0 ? "\n" : "   ");
        }
        if (n == 0) return "EVERY CELL: NO ANSWER";
        return String.format(Locale.US, "EVERY CELL: %d cells answered\nlowest no. %d %.3f V · highest no. %d %.3f V · gap %.0f mV\n\n",
                n, lo + 1, mv.get(lo) / 1000, hi + 1, mv.get(hi) / 1000, mv.get(hi) - mv.get(lo)) + t;
    }

    /** One listed reading, exactly as the car gives it, and which way of asking worked. */
    private static void line(StringBuilder b, CarData car, String label, int id, String first) {
        String val = null; double code = Double.NaN;
        List<String> order = new ArrayList<>();
        order.add(first);
        for (String d : DEVICES) if (!d.equals(first)) order.add(d);
        for (String cls : order) {
            for (int w = 0; w < CarData.RAW_WAYS && val == null; w++) {
                double v = car.raw(cls, id, w);
                if (CarData.usable(v)) val = num(v) + "   (" + name(cls) + " " + (w + 1) + ")";
                else if (Double.isNaN(code)) code = v;
            }
            if (val != null) break;
        }
        b.append(String.format(Locale.US, "%-19s ", label)).append(val != null ? val : "– (" + num(code) + ")").append('\n');
    }

    private static String name(String cls) { return cls.substring(0, cls.indexOf('.')); }
    static String num(double v) {
        return Double.isNaN(v) ? "nothing" : v == Math.rint(v) ? String.valueOf((long) v) : String.format(Locale.US, "%.3f", v);
    }
}
