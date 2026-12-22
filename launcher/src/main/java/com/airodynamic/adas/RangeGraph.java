package com.airodynamic.adas;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Range graph in the right window (user, 2026-11-21; redesigned 2026-11-22). For this trip, today or charge to charge:
 * NEDC (grey) = 480 km, WLTP (blue) = 420 km, EPA (purple) = WLTP − 12 %, each × battery health × the battery % at the
 * start, then straight down 1 km per km driven (parallel; your driving never changes them). My range (orange) = 100 %
 * your own driving: battery left ÷ your kWh/100 km over the last 20 km; it starts on the WLTP point, slides into your own
 * range over 5 km, and is smoothed over ~2 km (no jitter). This trip shows the last 30 km, zoomed, sliding right and
 * down; Today and Charge to charge show everything from 0, with where each line reaches 0 ahead. Read only.
 */
final class RangeGraph extends LinearLayout {
    static final double TRIP_KM = 30;   // This trip: widest window, then it slides (Air 2026-11-24)
    static final int NEDC = 0xFF9AA0A8, WLTP = 0xFF3AA0FF, EPA = 0xFFB388FF, MY = 0xFFFF8A1F;
    /** EPA (US test): no official Atto 3 figure, estimated as WLTP − 12 % (user, 2026-11-21). */
    static final double EPA_OF_WLTP = 0.88;

    private static final String[] MODES = {"Trip", "Today", "C to C"};   // short on the button (it didn't fit); the menu keeps the full names
    private static final String[] MENU = {"This trip", "Today", "Charge to charge"};
    private static final double STEP_KM = 0.1;
    private static final int MAX_POINTS = 900;
    static final double NEDC_KM = 480, WLTP_KM = 420;

    /** One view (trip / today / charge): where it started, and points {km, my range, the car's own range (NEDC) then}. */
    private static final class Series {
        final List<double[]> pts = new ArrayList<>();
        double soc0 = Double.NaN, health = 100, xRef;   // battery % and health at the start, and the km it was taken at
        double sm = Double.NaN, lastX = Double.NaN;      // smoothed My range
        double lv = Double.NaN;                          // the car's own range last seen (for the solid live lines)
        /** dashed lines (Air 2026-11-23): Today = each new trip (its start time), C to C = each new day (its date) */
        final List<Object[]> marks = new ArrayList<>();

        void clear() { pts.clear(); marks.clear(); soc0 = Double.NaN; sm = Double.NaN; lastX = Double.NaN; lv = Double.NaN; }

        /** (Air 2026-12-22) the solid live lines: k 0 NEDC = the car's own range, 1 WLTP = × 420/480, 2 EPA = WLTP × 0.88 */
        static double live(int k, double[] p) {
            double n = p.length > 2 ? p[2] : Double.NaN;
            return k == 0 ? n : k == 1 ? n * WLTP_KM / NEDC_KM : n * WLTP_KM / NEDC_KM * EPA_OF_WLTP;
        }

        void mark(double x, String label) { if (!pts.isEmpty()) marks.add(new Object[]{x, label}); }

        /** the three straight lines: k 0 NEDC, 1 WLTP, 2 EPA, at km x (never below 0) */
        double ref(int k, double x) {
            if (Double.isNaN(soc0)) return Double.NaN;
            double f = health / 100 * soc0 / 100;
            double start = k == 0 ? NEDC_KM * f : k == 1 ? WLTP_KM * f : WLTP_KM * f * EPA_OF_WLTP;
            return Math.max(0, start - (x - xRef));
        }

        void add(double x, double soc, double health, double own, double car) {
            if (!Double.isNaN(car)) lv = car;
            if (Double.isNaN(soc0) && !Double.isNaN(soc)) { soc0 = soc; this.health = health; xRef = x; }
            if (Double.isNaN(soc0)) return;
            // (Air 2026-11-29) each view keeps the battery as it was when it started (after charging / new day / new trip):
            // the views are meant to differ
            // (Air 2026-11-25: Today showed NEDC 165 / WLTP 141 after a night's charge) the battery is fuller than when this
            // view started: it was charged, so the official lines start again from the % now
            if (!Double.isNaN(soc) && soc > soc0 + 2) {
                soc0 = soc; this.health = health; xRef = x;
                // (Air 2026-11-30: Today's My range started low and climbed) My range starts again on the WLTP point too,
                // and the points from before charging at this same place (parked while charging) are dropped
                sm = Double.NaN;
                while (!pts.isEmpty() && pts.get(pts.size() - 1)[0] > x - 0.5) pts.remove(pts.size() - 1);
            }
            if (!pts.isEmpty() && x < pts.get(pts.size() - 1)[0]) x = pts.get(pts.size() - 1)[0];   // distance never goes back
            double w = Math.max(0, x - xRef);
            double wl = ref(1, x);
            // starts on the WLTP point, slides into your own range over the first 5 km
            double target = Double.isNaN(own) ? wl : (1 - Math.min(1, w / 5)) * wl + Math.min(1, w / 5) * own;
            if (Double.isNaN(sm)) sm = wl;
            else if (x > lastX) sm += (target - sm) * Math.min(1, (x - lastX) / 6.0);   // (Air 2026-12-03: option B) one smooth curve: changes spread over ~6 km, no small wobbles
            lastX = x;
            double[] p = {x, sm, lv};
            int n = pts.size();
            if (n < 2 || x - pts.get(n - 2)[0] >= STEP_KM) pts.add(p); else pts.set(n - 1, p);
            if (pts.size() > MAX_POINTS) {
                List<double[]> half = new ArrayList<>();
                for (int i = 0; i < pts.size(); i++) if (i % 2 == 0 || i == pts.size() - 1) half.add(pts.get(i));
                pts.clear(); pts.addAll(half);
            }
        }

        String save() {
            StringBuilder b = new StringBuilder(String.format(Locale.US, "%.2f,%.2f,%.3f,%.2f,%.3f|", soc0, health, xRef, sm, lastX));
            for (double[] p : pts) b.append(String.format(Locale.US, "%.2f,%.1f,%.1f;", p[0], p[1], p.length > 2 ? p[2] : Double.NaN));
            b.append('#');
            for (Object[] m : marks) b.append(String.format(Locale.US, "%.2f,%s;", (Double) m[0], m[1]));
            return b.toString();
        }

        void load(String s) {
            clear();
            if (s == null || !s.contains("|")) return;
            try {
                String[] h = s.substring(0, s.indexOf('|')).split(",");
                soc0 = Double.parseDouble(h[0]); health = Double.parseDouble(h[1]); xRef = Double.parseDouble(h[2]);
                sm = Double.parseDouble(h[3]); lastX = Double.parseDouble(h[4]);
                String body = s.substring(s.indexOf('|') + 1), mk = "";
                if (body.contains("#")) { mk = body.substring(body.indexOf('#') + 1); body = body.substring(0, body.indexOf('#')); }
                for (String part : body.split(";")) {
                    String[] v = part.split(",");
                    if (v.length >= 2) pts.add(new double[]{Double.parseDouble(v[0]), Double.parseDouble(v[1]), v.length > 2 ? Double.parseDouble(v[2]) : Double.NaN});
                }
                if (!pts.isEmpty()) lv = pts.get(pts.size() - 1)[2];
                for (String part : mk.split(";")) {
                    String[] v = part.split(",", 2);
                    if (v.length == 2) marks.add(new Object[]{Double.parseDouble(v[0]), v[1]});
                }
            } catch (Exception e) { clear(); }
        }

        Series copy() {
            Series c = new Series();
            c.pts.addAll(pts); c.marks.addAll(marks); c.soc0 = soc0; c.health = health; c.xRef = xRef; c.sm = sm; c.lastX = lastX; c.lv = lv;
            return c;
        }
    }

    private final Theme th;
    private final SharedPreferences store;
    private TextView pick;
    private final TextView[] fixedT = new TextView[3];   // the fixed (dashed) ranges in the top row
    private final Plot plot;
    private int mode;
    private final Rec rec;

    RangeGraph(Context c, Theme th) {
        super(c);
        this.th = th;
        store = c.getSharedPreferences("range_graph", Context.MODE_PRIVATE);
        mode = store.getInt("mode", 0);
        rec = Rec.get(c);

        setOrientation(VERTICAL);
        setBackground(Ui.round(th.card, th.line, 12, c));
        setPadding(Ui.dp(c, 8), Ui.dp(c, 3), Ui.dp(c, 6), Ui.dp(c, 2));
        LinearLayout top = new LinearLayout(c);
        top.setGravity(Gravity.CENTER_VERTICAL);
        // (Air 2026-12-22) dashed = fixed from the start (its km shown here), solid = live from the car (km at the line ends)
        String[] names = {"NEDC", "WLTP", "EPA"};
        int[] cols = {NEDC, WLTP, EPA};
        for (int k = 0; k < 3; k++) { fixedT[k] = fixedLegend(c, names[k], cols[k]); top.addView(fixedT[k]); }
        top.addView(legend(c, "My range", MY));
        top.addView(new View(c), new LayoutParams(0, 1, 1f));
        // one button: shows what you see; a tap pops up the choices (user, 2026-11-21: was three chips, "Charge" got cut off)
        pick = Ui.text(c, "", 10.5f, 0xFF2A1400, true);
        pick.setGravity(Gravity.CENTER);
        pick.setPadding(Ui.dp(c, 9), Ui.dp(c, 1), Ui.dp(c, 9), Ui.dp(c, 1));
        pick.setBackground(Ui.round(MY, MY, 10, c));
        pick.setOnClickListener(v -> openMenu());
        top.addView(pick, new LayoutParams(-2, -2));
        addView(top, new LayoutParams(-1, -2));
        plot = new Plot(c);
        addView(plot, new LayoutParams(-1, 0, 1f));
        showMode();
    }

    private TextView legend(Context c, String name, int color) {
        TextView t = Ui.text(c, "▬ " + name, 10.5f, th.muted, false);
        android.text.SpannableString s = new android.text.SpannableString(t.getText());
        s.setSpan(new android.text.style.ForegroundColorSpan(color), 0, 1, 0);
        t.setText(s);
        t.setPadding(0, 0, Ui.dp(c, 6), 0);
        return t;
    }

    /** a short dashed line in the colour, then the name; the fixed km is added as it is known */
    private TextView fixedLegend(Context c, String name, int color) {
        TextView t = Ui.text(c, name, 10.5f, th.muted, false);
        t.setTag(name);
        final float dd = getResources().getDisplayMetrics().density;
        android.graphics.drawable.Drawable dl = new android.graphics.drawable.Drawable() {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override public void draw(Canvas cv) {
                android.graphics.Rect b = getBounds();
                p.setColor(color); p.setStrokeWidth(2.2f * dd);
                float y = b.exactCenterY(), seg = 3.5f * dd;
                for (float x = b.left; x < b.right; x += seg * 2) cv.drawLine(x, y, Math.min(b.right, x + seg), y, p);
            }
            @Override public void setAlpha(int a) { }
            @Override public void setColorFilter(android.graphics.ColorFilter f) { }
            @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        };
        dl.setBounds(0, 0, Math.round(16 * dd), Math.round(6 * dd));
        t.setCompoundDrawables(dl, null, null, null);
        t.setCompoundDrawablePadding(Math.round(3 * dd));
        t.setPadding(0, 0, Ui.dp(c, 8), 0);
        return t;
    }

    /** the fixed km next to each name in the top row (set after drawing, not during it) */
    private void showFixed(double[] v) {
        for (int k = 0; k < 3; k++) {
            String s = fixedT[k].getTag() + (Double.isNaN(v[k]) ? "" : "  " + Math.round(v[k]));
            android.text.SpannableString sp = new android.text.SpannableString(s);
            int at = s.indexOf("  ");
            if (at > 0) { sp.setSpan(new android.text.style.ForegroundColorSpan(th.text), at, s.length(), 0); sp.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), at, s.length(), 0); }
            if (!s.equals(fixedT[k].getText().toString())) fixedT[k].setText(sp);
        }
    }

    private void showMode() {
        pick.setText(MODES[mode] + " ▾");
        plot.invalidate();
    }

    private void openMenu() {
        Context c = getContext();
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(VERTICAL);
        box.setBackground(Ui.round(th.panel, 0xFF3A6FD8, 12, c));
        int pad = Ui.dp(c, 2);
        box.setPadding(pad, pad, pad, pad);
        final android.widget.PopupWindow pw = new android.widget.PopupWindow(box, Ui.dp(c, 190), -2, true);
        for (int i = 0; i < 3; i++) {
            final int m = i;
            boolean on = i == mode;
            TextView t = Ui.text(c, (on ? "✓ " : "") + MENU[i], 14, on ? MY : th.text, on);
            t.setPadding(Ui.dp(c, 14), Ui.dp(c, 10), Ui.dp(c, 14), Ui.dp(c, 10));
            if (on) t.setBackground(Ui.round(0x33FF8A1F, 0x33FF8A1F, 10, c));
            t.setOnClickListener(v -> { mode = m; store.edit().putInt("mode", m).apply(); showMode(); pw.dismiss(); });
            box.addView(t, new LayoutParams(-1, -2));
        }
        pw.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));   // a tap outside closes it
        pw.setOutsideTouchable(true);
        pw.setElevation(Ui.dp(c, 8));
        pw.showAsDropDown(pick, 0, Ui.dp(c, 4), Gravity.END);
    }

    /** Redraw with the newest readings (the recording itself runs all the time in {@link Rec}). */
    // (Air 2026-11-28: by voice it changed once, then not again) follow the saved view the moment it changes, parked too
    private final SharedPreferences.OnSharedPreferenceChangeListener modeWatch = (sp, key) -> {
        if ("mode".equals(key)) { int m = sp.getInt("mode", 0); post(() -> { if (m != mode) { mode = m; showMode(); refresh(); } }); }
    };
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); store.registerOnSharedPreferenceChangeListener(modeWatch); int m = store.getInt("mode", 0); if (m != mode) { mode = m; showMode(); } }
    @Override protected void onDetachedFromWindow() { store.unregisterOnSharedPreferenceChangeListener(modeWatch); super.onDetachedFromWindow(); }

    void refresh() {
        // the view can be changed by voice (Air 2026-11-26): follow what's saved
        int m = store.getInt("mode", 0);
        if (m != mode) post(() -> { mode = m; showMode(); });
        plot.postInvalidate();
    }

    /**
     * The recording (user, 2026-11-21: "this trip 3 km already but the graph didn't develop"): it used to record only
     * while the launcher screen was showing, so a drive with another app in front was missed. Now it listens to the car
     * all the time, next to the trip energy counter.
     */
    static final class Rec implements CarData.Listener {
        private static Rec instance;
        static synchronized Rec get(Context c) {
            if (instance == null) {
                instance = new Rec(c.getApplicationContext());
                CarData.get(c).addListener(instance);
            }
            return instance;
        }
        private final Context app;
        private final SharedPreferences store;
        final Series[] series = {new Series(), new Series(), new Series()};
        private double lastTripKm = -1, lastTodayKm = -1, totalKm, chargeBaseKm;
        private double lastTodayKwh = -1, chargeKwh;   // (Air 2026-12-22) kWh used since the last charge, for the Cost card
        private long tripStart;
        private double lastSoc = Double.NaN;
        private String day;
        private long savedAt;

        private Rec(Context app) {
            this.app = app;
            store = app.getSharedPreferences("range_graph", Context.MODE_PRIVATE);
            day = store.getString("day", "");
            // new format (2026-11-22): fresh start for all three views
            series[0].load(store.getString("trip2", ""));
            lastTripKm = Double.longBitsToDouble(store.getLong("tripKm", Double.doubleToLongBits(-1)));
            tripStart = store.getLong("tripStart", 0);
            series[1].load(store.getString("today2", ""));
            series[2].load(store.getString("charge2", ""));
            totalKm = Double.longBitsToDouble(store.getLong("total", 0));
            chargeBaseKm = Double.longBitsToDouble(store.getLong("chargeBase", 0));
            chargeKwh = Double.longBitsToDouble(store.getLong("chargeKwh", 0));
        }

        /** kWh used since the battery was last charged (Cost card, Charge to charge) */
        synchronized double chargeKwh() { return chargeKwh; }

        /** {NEDC (the car's display), WLTP (× 420/480), My range (100 % your own driving)}; NaN when unknown. */
        static double[] ranges(Context c, CarData.State s) {
            double nedc = s.rangeKm >= 0 ? s.rangeKm : Double.NaN;
            double wltp = !Double.isNaN(nedc) ? nedc * WLTP_KM / NEDC_KM : Double.NaN;
            return new double[]{nedc, wltp, ownRange(c, s)};
        }

        /** battery left ÷ your kWh/100 km (last 15 km + the latest 5 km once more, else 50 km, else the car's figure) × 100 */
        static double ownRange(Context c, CarData.State s) {
            double left = !Double.isNaN(s.battLeftKwh) ? s.battLeftKwh : !Double.isNaN(s.socPct) ? s.socPct / 100 * 60.48 * (Double.isNaN(s.healthPct) ? 1 : s.healthPct / 100.0) : Double.NaN;
            TripEnergy te = TripEnergy.get(c);
            Prefs pr = new Prefs(c);
            double mine = te.myAvgRecent(pr.myPastKm(), pr.myAheadKm());
            if (Double.isNaN(mine)) mine = te.myAvg50();
            if (Double.isNaN(mine)) mine = s.last50;
            return !Double.isNaN(left) && !Double.isNaN(mine) && mine > 3 ? left / mine * 100 : Double.NaN;
        }

        @Override public synchronized void onCar(CarData.State s) {
            TripEnergy te = TripEnergy.get(app);
            double own = ownRange(app, s);
            double health = te.health();   // the battery health calibrated every day from your driving (Air 2026-11-22)
            String today = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date());
            if (!today.equals(day)) {
                // C to C: a dashed line where the new day starts, with its date
                if (!day.isEmpty()) series[2].mark(totalKm - chargeBaseKm, new java.text.SimpleDateFormat("dd/MM", Locale.US).format(new java.util.Date()));
                day = today; series[1].clear(); lastTodayKm = -1; lastTodayKwh = -1;
            }
            double tk = te.todayKm();
            if (lastTodayKm >= 0) totalKm += tk >= lastTodayKm ? tk - lastTodayKm : tk;
            lastTodayKm = tk;
            double tkw = te.todayKwh();
            if (lastTodayKwh >= 0) chargeKwh += tkw >= lastTodayKwh ? tkw - lastTodayKwh : tkw;
            lastTodayKwh = tkw;
            // charged: battery % went up while parked in P -> "Charge to charge" starts again (from the % after charging)
            boolean still = (Double.isNaN(s.speedKmh) || s.speedKmh < 1) && s.gear >= 0 && s.gear < 2;
            if (!Double.isNaN(s.socPct)) {
                if (!Double.isNaN(lastSoc) && still && s.socPct >= lastSoc + 1) { series[2].clear(); chargeBaseKm = totalKm; chargeKwh = 0; }
                if (Double.isNaN(lastSoc) || !still || s.socPct < lastSoc || s.socPct >= lastSoc + 1) lastSoc = s.socPct;
            }
            // a real new trip (car turned off, or Reset) starts the trip view again
            if (te.startedAt != tripStart) {
                if (tripStart != 0 || te.km < lastTripKm - 1) {
                    series[0].clear();
                    // Today: a dashed line where the new trip starts, with its start time
                    series[1].mark(tk, new java.text.SimpleDateFormat("HH:mm", Locale.US).format(new java.util.Date()));
                }
                tripStart = te.startedAt;
            }
            lastTripKm = te.km;
            double car = s.rangeKm > 0 ? s.rangeKm : Double.NaN;   // the car's own range now: the solid live lines
            series[0].add(te.km, s.socPct, health, own, car);
            series[1].add(tk, s.socPct, health, own, car);
            series[2].add(totalKm - chargeBaseKm, s.socPct, health, own, car);
            if (s.at - savedAt > 30_000) {
                savedAt = s.at;
                store.edit().putString("day", day).putString("trip2", series[0].save()).putLong("tripKm", Double.doubleToLongBits(lastTripKm)).putLong("tripStart", tripStart)
                        .putString("today2", series[1].save()).putString("charge2", series[2].save())
                        .putLong("total", Double.doubleToLongBits(totalKm)).putLong("chargeBase", Double.doubleToLongBits(chargeBaseKm)).putLong("chargeKwh", Double.doubleToLongBits(chargeKwh)).apply();
            }
        }

        synchronized Series copy(int mode) { return series[mode].copy(); }

        /** (Air 2026-11-25: "the AI says different numbers from the screen") the four numbers at the right end of the
         *  graph view the driver has chosen: {NEDC, WLTP, EPA, My range}, NaN when not known yet. */
        synchronized double[] shown() {
            int m = app.getSharedPreferences("range_graph", Context.MODE_PRIVATE).getInt("mode", 0);
            Series sr = series[Math.max(0, Math.min(2, m))];
            if (sr.pts.isEmpty()) sr = series[0];
            if (sr.pts.isEmpty()) return new double[]{Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN};
            double[] p = sr.pts.get(sr.pts.size() - 1);
            double x = p[0];
            // (Air 2026-12-22) the line ends show the live numbers (solid lines); the fixed ones (dashed) come after
            double[] o = new double[7];
            for (int k = 0; k < 3; k++) { double lv = Series.live(k, p); o[k] = Double.isNaN(lv) ? sr.ref(k, x) : lv; o[4 + k] = sr.ref(k, x); }
            o[3] = p[1];
            return o;
        }
    }

    /** The drawing: grid, the three straight lines, My range as a smooth curve, a dot and the km of each at your position. */
    private final class Plot extends View {
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), grid = new Paint(), text = new Paint(Paint.ANTI_ALIAS_FLAG), dash = new Paint(Paint.ANTI_ALIAS_FLAG), fixed = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float d;
        private double curLo = Double.NaN, curHi = Double.NaN;   // the height shown, gliding towards the wanted one
        private double pan, panMax, spanKm = 10, downPan;        // This trip: km dragged back from now
        private float downX;
        private long touchedAt;

        @Override public boolean onTouchEvent(android.view.MotionEvent e) {
            if (mode != 0 || panMax <= 0) return super.onTouchEvent(e);
            float plotW = Math.max(1, getWidth() - 50 * d);
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    downX = e.getX(); downPan = pan; touchedAt = android.os.SystemClock.uptimeMillis();
                    getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    // drag right = look back (older km come in from the left), drag left = towards now
                    pan = Math.max(0, Math.min(panMax, downPan + (e.getX() - downX) / plotW * spanKm));
                    touchedAt = android.os.SystemClock.uptimeMillis();
                    invalidate();
                    return true;
                default:
                    touchedAt = android.os.SystemClock.uptimeMillis();
                    postInvalidateDelayed(20_100);   // then it starts gliding back to now
                    return true;
            }
        }
        private int curMode = -1;

        Plot(Context c) {
            super(c);
            d = getResources().getDisplayMetrics().density;
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeCap(Paint.Cap.ROUND);
            line.setStrokeJoin(Paint.Join.ROUND);
            dash.setStyle(Paint.Style.STROKE);
            dash.setPathEffect(new android.graphics.DashPathEffect(new float[]{6 * d, 6 * d}, 0));
            fixed.setStyle(Paint.Style.STROKE);
            fixed.setStrokeWidth(1.8f * d);
            fixed.setPathEffect(new android.graphics.DashPathEffect(new float[]{7 * d, 5 * d}, 0));
            grid.setColor((th.line & 0x00FFFFFF) | 0x80000000);
            grid.setStrokeWidth(d);
        }

        @Override protected void onDraw(Canvas cv) {
            Series sr = rec.copy(mode);
            List<double[]> pts = sr.pts;
            float w = getWidth(), h = getHeight();
            text.setTextSize(13.5f * d);
            text.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            float labW = text.measureText("888 km");
            float left = 0, right = w - labW - 10 * d, top = 6 * d, bottom = h - 14 * d;   // (Air 2026-12-22) lines from the left edge
            text.setTextSize(11f * d);
            text.setColor(th.muted);
            text.setTypeface(android.graphics.Typeface.DEFAULT);
            if (pts.isEmpty() || Double.isNaN(sr.soc0)) {
                post(() -> showFixed(new double[]{Double.NaN, Double.NaN, Double.NaN}));
                String msg = "fills in as you drive";
                cv.drawText(msg, (left + right - text.measureText(msg)) / 2, (top + bottom) / 2, text);
                return;
            }
            double xc = pts.get(pts.size() - 1)[0];
            boolean trip = mode == 0;
            // (Air 2026-11-23/24) all views start 10 km wide. This trip grows to 30 km (was 50), then slides with you and can be
            // dragged back; Today / C to C grow to show everything from the start to now (no sliding).
            double maxPan = trip ? Math.max(0, xc - sr.xRef - TRIP_KM) : 0;
            if (pan > maxPan) pan = maxPan;
            if (trip && pan > 0 && android.os.SystemClock.uptimeMillis() - touchedAt > 20_000) {   // left alone: glide back to now
                pan = pan < 0.3 ? 0 : pan * 0.8;
                postInvalidateDelayed(40);
            }
            double xView = trip ? xc - pan : xc;   // the right edge of what is shown
            double xs = trip ? Math.max(sr.xRef, xView - TRIP_KM) : sr.xRef;
            double xe = Math.max(xs + 10, xView);
            spanKm = xe - xs; panMax = maxPan;
            // up: just around the lines in the window
            double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
            for (int k = 0; k < 3; k++) for (double x : new double[]{xs, Math.min(xView, xe)}) { double v = sr.ref(k, x); lo = Math.min(lo, v); hi = Math.max(hi, v); }
            for (double[] p : pts) if (p[0] >= xs && p[0] <= xView) {
                lo = Math.min(lo, p[1]); hi = Math.max(hi, p[1]);
                for (int k = 0; k < 3; k++) { double lv = Series.live(k, p); if (!Double.isNaN(lv)) { lo = Math.min(lo, lv); hi = Math.max(hi, lv); } }
            }
            double pad = Math.max(8, (hi - lo) * 0.12); lo = Math.max(0, lo - pad); hi += pad;
            // glide smoothly to the new height (no jumps) as the window moves right and down
            if (curMode != mode || Double.isNaN(curLo)) { curLo = lo; curHi = hi; curMode = mode; }
            else {
                curLo += (lo - curLo) * 0.2; curHi += (hi - curHi) * 0.2;
                if (Math.abs(lo - curLo) > 0.5 || Math.abs(hi - curHi) > 0.5) postInvalidateDelayed(40);
            }
            final double yLo = curLo, yHi = Math.max(curLo + 10, curHi);
            final double fxs = xs, fxe = xe;
            java.util.function.DoubleUnaryOperator X = x -> left + (right - left) * (x - fxs) / (fxe - fxs);
            java.util.function.DoubleUnaryOperator Y = v -> bottom - (bottom - top) * (v - yLo) / (yHi - yLo);
            for (int g = 0; g <= 2; g++) {
                float y = top + (bottom - top) * g / 2f;
                cv.drawLine(left, y, right, y, grid);
                cv.drawText(String.valueOf(Math.round(yHi - (yHi - yLo) * g / 2.0)), 2 * d, g == 2 ? y - 3 * d : y + 11 * d, text);
            }
            for (int g = 0; g <= 2; g++) {
                double xv = xs + (xe - xs) * g / 2;
                float x = (float) X.applyAsDouble(xv);
                cv.drawLine(x, top, x, bottom, grid);
                String lab = String.format(Locale.US, "%.0f km", xv - sr.xRef);
                if (g == 0 && xv - sr.xRef < 0.5) lab = "0";
                float tw = text.measureText(lab);
                cv.drawText(lab, g == 0 ? x : g == 1 ? x - tw / 2 : x - tw, h - 1.5f * d, text);
            }
            cv.save();
            cv.clipRect(left, top - 4 * d, right + 2 * d, bottom + 4 * d);
            int[] colors = {NEDC, WLTP, EPA, MY};
            float[] endX = new float[4], endY = new float[4];
            double[] endV = new double[4];
            // (Air 2026-12-22) the three straight lines fixed from the start: dashed; their km go in the top row
            final double[] fixedNow = new double[3];
            for (int k = 0; k < 3; k++) {
                double zeroX = sr.xRef + sr.ref(k, sr.xRef);
                double x1 = Math.min(xView, zeroX);
                fixed.setColor(colors[k]);
                cv.drawLine((float) X.applyAsDouble(xs), (float) Y.applyAsDouble(sr.ref(k, xs)), (float) X.applyAsDouble(x1), (float) Y.applyAsDouble(sr.ref(k, x1)), fixed);
                endX[k] = (float) X.applyAsDouble(xView); endY[k] = (float) Y.applyAsDouble(sr.ref(k, xView)); endV[k] = sr.ref(k, xView);
                fixedNow[k] = sr.ref(k, xView);
            }
            post(() -> showFixed(fixedNow));
            // the solid live lines: the car's own range as you drove (NEDC), WLTP and EPA worked out from it
            for (int k = 0; k < 3; k++) {
                path.reset();
                float qx = 0, qy = 0;
                boolean on = false;
                double[] lastP = null;
                for (double[] p : pts) {
                    if (p[0] < xs) continue;
                    if (p[0] > xView + 0.05) break;
                    double v = Series.live(k, p);
                    if (Double.isNaN(v)) continue;
                    lastP = p;
                    float x = (float) X.applyAsDouble(p[0]), y = (float) Y.applyAsDouble(v);
                    if (!on) { path.moveTo(x, y); on = true; }
                    else path.quadTo(qx, qy, (qx + x) / 2, (qy + y) / 2);
                    qx = x; qy = y;
                }
                if (!on) continue;   // no car range yet: the line end keeps the fixed km
                path.lineTo(qx, qy);
                line.setColor(colors[k]);
                line.setStrokeWidth(2.2f * d);
                cv.drawPath(path, line);
                endX[k] = qx; endY[k] = qy; endV[k] = Series.live(k, lastP);
            }
            // dashed lines: Today = each trip's start (time), C to C = each day's start (date)
            if (!trip) {
                dash.setColor((th.muted & 0x00FFFFFF) | 0xB0000000); dash.setStrokeWidth(1.2f * d);
                text.setTextSize(10f * d); text.setColor(th.muted); text.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                for (Object[] m : sr.marks) {
                    double mx = (Double) m[0];
                    if (mx <= xs + 0.05 || mx > xe + 0.05) continue;   // a trip that just started sits right at the edge: shown too
                    float x = (float) X.applyAsDouble(mx);
                    cv.drawLine(x, top + 12 * d, x, bottom, dash);
                    String lab = (String) m[1];
                    cv.drawText(lab, x - text.measureText(lab) / 2, top + 9 * d, text);
                }
            }
            // My range: a smooth curve through its points
            path.reset();
            float px = 0, py = 0;
            boolean started = false;
            double[] at = null;   // My range at the right edge of what is shown
            for (double[] p : pts) {
                if (p[0] < xs) continue;
                if (p[0] > xView + 0.05) break;
                at = p;
                float x = (float) X.applyAsDouble(p[0]), y = (float) Y.applyAsDouble(p[1]);
                if (!started) { path.moveTo(x, y); started = true; }
                else path.quadTo(px, py, (px + x) / 2, (py + y) / 2);
                px = x; py = y;
            }
            if (started) path.lineTo(px, py);
            line.setColor(MY);
            line.setStrokeWidth(2.8f * d);
            cv.drawPath(path, line);
            double[] last = at != null ? at : pts.get(pts.size() - 1);
            endX[3] = (float) X.applyAsDouble(last[0]); endY[3] = (float) Y.applyAsDouble(last[1]); endV[3] = last[1];
            if (pan > 0) {   // looking back: say how far back, tap-free (it glides back to now by itself)
                text.setTextSize(10.5f * d); text.setColor(th.muted); text.setTypeface(android.graphics.Typeface.DEFAULT);
                String back = String.format(Locale.US, "◀ %.0f km back · drag right for now", pan);
                cv.drawText(back, left + 4 * d, top + 12 * d, text);
            }
            cv.restore();
            // dots and the km of each line at your position, kept apart so they never sit on top of each other
            text.setTextSize(13.5f * d);
            text.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            Integer[] order = {0, 1, 2, 3};
            java.util.Arrays.sort(order, (a, b) -> Float.compare(endY[a], endY[b]));
            float[] ly = new float[4];
            float prev = -1e9f;
            for (int i : order) { ly[i] = Math.max(Math.max(endY[i] + 5f * d, top + 10 * d), prev + 13.5f * d); prev = ly[i]; }
            float over = prev - (bottom + 4 * d);
            Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
            for (int i = 0; i < 4; i++) {
                if (over > 0) ly[i] -= over;
                dot.setColor(colors[i]);
                cv.drawCircle(endX[i], endY[i], (i == 3 ? 3.4f : 2.8f) * d, dot);
                text.setColor(colors[i]);
                cv.drawText(Math.round(endV[i]) + " km", Math.min(endX[i] + 8 * d, w - labW - 2 * d), ly[i], text);
            }
        }
    }
}
