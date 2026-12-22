package com.airodynamic.adas;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The home screen: three windows and the trip graph (see rebuild()).
 * Other apps open full screen (this car can't put them in a window); Home comes back here.
 */
public class LauncherActivity extends Activity implements CarData.Listener, SettingsDialog.Host {

    /** Sent to the Engine Sound app so it can match the launcher's colours. */
    public static final String ACTION_THEME = "com.airodynamic.adas.THEME";
    public static final String ACTION_THEME_REQUEST = "com.airodynamic.adas.THEME_REQUEST";
    /** a colour chosen in Ghost Race's settings (its own process): {@code t} = BLUE, GREEN ... */
    public static final String ACTION_SET_THEME = "com.airodynamic.adas.SET_THEME";
    private final android.content.BroadcastReceiver setThemeRx = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, android.content.Intent i) {
            String t = i.getStringExtra("t");
            if (t != null) runOnUiThread(() -> { try { prefs.setTheme(Theme.valueOf(t)); rebuild(); } catch (Throwable ignored) { } });
        }
    };

    private Prefs prefs;
    private Theme theme;            // what is on screen now (may be Sport via Auto Sport)
    /** Engine Sound + Ghost Race, kept alive for the whole launcher session (sound never restarts). */
    private EngineHost engineHost;

    private EngineHost engineHost() {
        if (engineHost == null) {
            engineHost = new EngineHost(this);
            engineHost.setGhostListener(open -> rebuild());   // Ghost Race opens wide, closes back
            engineHost.setGhostArea(this::ghostArea);
            engineHost.setWindowAreas(() -> box(frames[2]), () -> box(frames[1]), () -> box(frames[0]));
        }
        return engineHost;
    }
    static final String ACTION_MUSIC_BOX = "com.airodynamic.adas.MUSIC_BOX";
    private final android.content.BroadcastReceiver videoSizedRx = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, android.content.Intent i) {
            if (panels[2] instanceof InfoPanel) ((InfoPanel) panels[2]).musicBig(i.getBooleanExtra("big", false));
        }
    };
    private final android.content.BroadcastReceiver ghostSlotRx = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, android.content.Intent i) { if (i.getIntExtra("mode", -1) == 0) MusicCard.closeBig(); }
    };
    private final android.content.BroadcastReceiver ghostStopped = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, android.content.Intent i) { if (engineHost != null) engineHost.ghostWindowClosed(); }
    };
    private boolean sportOn;        // Auto Sport currently active
    private long scoredTrip; private double scoredKm;   // the trip the last score was shown for
    private long lastCarAt, careCheckAt; private int lastPowerLv = -1;
    private int[] winOrder = {2, 1, 0};
    /** Screen box covering the first two windows (left + middle), for the Ghost Race window. */
    private int[] box(View v) {
        if (v == null || v.getWidth() == 0) return null;
        int[] l = new int[2]; v.getLocationOnScreen(l);
        return new int[]{l[0], l[1], v.getWidth(), v.getHeight()};
    }
    private int[] ghostArea() {
        View a = frames[2], b = frames[1];   // info + engine (the trip window is never covered)
        if (a == null || b == null || a.getWidth() == 0) return null;
        int[] la = new int[2], lb = new int[2];
        a.getLocationOnScreen(la); b.getLocationOnScreen(lb);
        int x0 = Math.min(la[0], lb[0]), y0 = Math.min(la[1], lb[1]);
        int x1 = Math.max(la[0] + a.getWidth(), lb[0] + b.getWidth()), y1 = Math.max(la[1] + a.getHeight(), lb[1] + b.getHeight());
        return new int[]{x0, y0, x1 - x0, y1 - y0};
    }
    private final CameraFeed feed = new CameraFeed();
    private final Panel[] panels = new Panel[3];
    private TurnCamera turnCam;
    private final FrameLayout[] bodies = new FrameLayout[3];
    private final LinearLayout[] frames = new LinearLayout[3];
    private boolean resumed;

    private final BroadcastReceiver themeRequest = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { sendTheme(); }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ambient.get(this);   // ambient light by gear, keeps working while other apps are open
        Ambient.onChange = ambientChanged;   // the theme can follow the ambient colour
        checkUpdates.run();
        prefs = new Prefs(this);
        try { ChargeLog.get(this); } catch (Throwable ignored) { }   // charging log records all the time (2026-12-05)
        SpeedAlert.get(this);   // my speed limit warning, also while other apps are open
        TripEnergy.get(this);   // counts this trip's energy even while other apps are open
        AiChat.sync(this);      // "Hey Natee chat" wake word, when switched on in Settings
        turnCam = new TurnCamera(this, feed, prefs);
        registerReceiver(themeRequest, new IntentFilter(ACTION_THEME_REQUEST));
        registerReceiver(setThemeRx, new IntentFilter(ACTION_SET_THEME));
        registerReceiver(ghostStopped, new IntentFilter(GhostActivity.ACTION_STOPPED));
        // big music box (2026-12-06): it sits where big Ghost Race does; Ghost Race going big puts it back small,
        // and a small Ghost Race map moves to the right place out of its way
        registerReceiver(ghostSlotRx, new IntentFilter(GhostActivity.ACTION_SLOT));
        registerReceiver(videoSizedRx, new IntentFilter(VideoActivity.ACTION_SIZED));
        registerReceiver(pipRx, new IntentFilter(ACTION_PIP));
        registerReceiver(videoSizedRx, new IntentFilter(ACTION_MUSIC_BOX));   // voice: music box big / small (2026-12-06)
        MusicCard.bigArea = this::ghostArea;
        MusicCard.onBig = () -> { try { sendBroadcast(new android.content.Intent(GhostActivity.ACTION_MOVE).setPackage(getPackageName()).putExtra("music", true)); } catch (Throwable ignored) { } };
        rebuild();
        ensureLocation();
        takeShare(getIntent());
        takeVoice(getIntent());
    }

    /** A place shared to NATEE (ShareActivity): open Ghost Race on it. */
    private void takeShare(Intent i) {
        if (i == null || (!i.hasExtra(ShareActivity.TEXT) && !i.hasExtra(ShareActivity.TITLE))) return;
        String text = i.getStringExtra(ShareActivity.TEXT), title = i.getStringExtra(ShareActivity.TITLE);
        i.removeExtra(ShareActivity.TEXT); i.removeExtra(ShareActivity.TITLE);
        String share = (text == null || text.isEmpty() ? "" : "&share_text=" + android.net.Uri.encode(text))
                + (title == null || title.isEmpty() ? "" : "&share_title=" + android.net.Uri.encode(title));
        if (share.isEmpty()) return;
        final String s = share;
        // after the screen is laid out, so the Ghost Race window gets its place
        getWindow().getDecorView().postDelayed(() -> engineHost().shareToGhost(s), 600);
    }

    /**
     * Location was never actually switched on for the launcher (2026-11-11: Ghost Race said "couldn't
     * get a location fix" while Firefox found it). Switch it on through the car's own ADB, like Now
     * playing; if that fails, show Android's normal question. Then start GPS again.
     */
    private void ensureLocation() {
        final String fine = android.Manifest.permission.ACCESS_FINE_LOCATION;
        if (checkSelfPermission(fine) == android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        new Thread(() -> {
            try {
                Updater.adbShell(this, "pm grant " + getPackageName() + " android.permission.ACCESS_FINE_LOCATION; pm grant "
                        + getPackageName() + " android.permission.ACCESS_COARSE_LOCATION");
            } catch (Throwable ignored) { }
            runOnUiThread(() -> {
                if (checkSelfPermission(fine) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    TripEnergy.get(this).restartGps(this);
                    android.widget.Toast.makeText(this, "Location switched on for NATEE", android.widget.Toast.LENGTH_SHORT).show();
                } else {
                    try { requestPermissions(new String[]{fine, android.Manifest.permission.ACCESS_COARSE_LOCATION}, 7); } catch (Throwable ignored) { }
                }
            });
        }).start();
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == 7) TripEnergy.get(this).restartGps(this);
    }

    @Override protected void onDestroy() {
        try { unregisterReceiver(themeRequest); } catch (Exception ignored) {}
        try { unregisterReceiver(setThemeRx); } catch (Exception ignored) {}
        try { unregisterReceiver(ghostStopped); } catch (Exception ignored) {}
        try { unregisterReceiver(ghostSlotRx); } catch (Exception ignored) {}
        try { unregisterReceiver(videoSizedRx); } catch (Exception ignored) {}
        try { unregisterReceiver(pipRx); } catch (Exception ignored) {}
        if (turnCam != null) turnCam.release();
        super.onDestroy();
    }

    @Override public void onBackPressed() { /* home screen: nothing behind it */ }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        takeShare(intent);
        takeVoice(intent);
    }

    /** Voice commands for the middle window (Air 2026-11-26): Engine Sound on/off, Ghost Race big / modes / route options. */
    static final String VOICE = "natee_voice";
    private void takeVoice(Intent i) {
        String v = i == null ? null : i.getStringExtra(VOICE);
        if (v == null) return;
        i.removeExtra(VOICE);
        getWindow().getDecorView().postDelayed(() -> {
            if (v.equals("engine_on") || v.equals("engine_off")) engineHost().engine(v.equals("engine_on"));
            else if (v.equals("swap")) { prefs.setInfoLeft(!prefs.infoLeft()); rebuild(); }
            else if (v.equals("theme:AMBIENT")) { prefs.setThemeAmbient(true); rebuild(); }
            else if (v.startsWith("theme:")) { try { prefs.setTheme(Theme.valueOf(v.substring(6))); rebuild(); } catch (Throwable ignored) { } }
            else if (v.startsWith("sound:")) engineHost().chooseSound(v.substring(6));
            else if (v.startsWith("gauge:")) engineHost().chooseGauge(v.substring(6));
            else if (v.startsWith("level:")) {   // level:<part>:<0-5 or -1>:<delta>
                String[] p = v.split(":");
                try { engineHost().soundLevel(p[1], Integer.parseInt(p[2]), Integer.parseInt(p[3])); } catch (Throwable ignored) { }
            }
            else if (v.startsWith("ghostv:")) sendBroadcast(new Intent(GhostActivity.ACTION_VOICE).setPackage(getPackageName()).putExtra("cmd", v.substring(7)));   // (2026-12-22) race voice commands: the window stays as it is
            else if (v.startsWith("ghost:")) engineHost().shareToGhost("&ghost_cmd=" + android.net.Uri.encode(v.substring(6)));
            else if (v.equals("settings")) openSettings();
            else if (v.equals("netflix") && panels[2] instanceof InfoPanel) ((InfoPanel) panels[2]).openNetflix();   // (test, 2026-12-06)
            else if (v.equals("video") && panels[2] instanceof InfoPanel) ((InfoPanel) panels[2]).openVideoVoice();   // (2026-12-06)   // (2026-12-05) the Car care pop-up's "Open Car care"
        }, 600);
    }

    /** newest build on GitHub when it is newer than this one (else 0); checked at start and every 6 hours */
    static volatile int updateAvailable;
    private final android.os.Handler updH = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable checkUpdates = new Runnable() {
        @Override public void run() {
            new Thread(() -> {
                int latest = Updater.latestBuild();
                int mine = 0;
                try { mine = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode; } catch (Exception ignored) { }
                int avail = latest > mine ? latest : 0;
                if (avail != updateAvailable) { updateAvailable = avail; runOnUiThread(() -> rebuild()); }
            }).start();
            updH.postDelayed(this, 6 * 3600_000L);
        }
    };

    private Theme effectiveTheme() {
        // (Air 2026-11-27) your own screen colour for each gear, Auto Sport and a door open (replaces "match ambient light")
        if (prefs.screenByState()) {
            String st = doorOpenNow ? "DOOR" : sportOn ? "SPORT" : stateGear >= 0 ? Prefs.SCREEN_STATES[stateGear] : "";
            String t = st.isEmpty() ? "" : prefs.screenTheme(st);
            if (!t.isEmpty()) try { return Theme.valueOf(t); } catch (Exception ignored) { }
            return sportOn ? Theme.RED : prefs.theme();
        }
        return sportOn ? Theme.RED : prefs.theme();
    }
    private int stateGear = -1;
    private boolean doorOpenNow;
    /** the ambient colour changed: rebuild in the new colour when the theme follows it */
    // (Air 2026-11-27 crash: the ambient light's own thread rebuilt the screen) always on the screen's thread
    private final Runnable ambientChanged = () -> runOnUiThread(() -> { if (prefs.themeAmbient() && effectiveTheme() != theme) rebuild(); });

    /**
     * Builds the whole screen for the current theme (user's layout, 2026-11-10):
     * no clock line and no app bars; left = ChatGPT + shortcuts + trip energy,
     * middle = Engine Sound (side camera covers it while signalling), right = Info,
     * and the trip graph along the bottom.
     */
    /** NATEE Settings on top (Air 2026-11-22: the Ghost Race map covered it): Ghost Race steps back while it's open. */
    private boolean settingsOpen;
    private void openSettings() {
        if (engineHost != null && engineHost.ghostOpen()) {
            settingsOpen = true;
            sendBroadcast(new Intent(GhostActivity.ACTION_HIDE).setPackage(getPackageName()));
        }
        SettingsDialog.show(this, theme, prefs, this);
    }

    // ---- (Air 2026-12-08) Netflix / YouTube's own small "picture-in-picture" window: made big over the Info + Engine
    // windows (where big Ghost Race sits), Ghost Race on the right. Through the car's ADB; Android may refuse it.
    static final String ACTION_PIP = "com.airodynamic.adas.PIP_SIZE";
    private int[] pipAskedSmall;
    /** the window's bounds {l, t, r, b} from "am stack list" */
    private static int[] pipBounds(String list, int id) {
        for (String part : list.split("Stack id=")) {
            if (!part.startsWith(id + " ")) continue;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("bounds=\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]").matcher(part);
            if (m.find()) return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4))};
        }
        return null;
    }
    private final BroadcastReceiver pipRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { pipResize(i.getBooleanExtra("big", true), true); }
    };
    /** the picture-in-picture window's stack id from "am stack list" (-1 = none) */
    private static int pinnedStack(String list) {
        int best = -1;
        for (String part : list.split("Stack id=")) {
            String low = part.toLowerCase(java.util.Locale.US).replace("displaywindowingmode", "dwm");
            if (!(low.contains("windowingmode=pinned") || low.contains("mode=pinned") || low.contains("pinned"))) continue;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\s*(\\d+)").matcher(part);
            if (m.find()) best = Integer.parseInt(m.group(1));
        }
        return best;
    }
    private void pipSay(String t) { runOnUiThread(() -> android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_LONG).show()); }
    /** the app in the picture-in-picture window (e.g. com.netflix.mediaclient), or null */
    private static String pipPackage(String list, int id) {
        for (String part : list.split("Stack id=")) {
            if (!part.startsWith(id + " ")) continue;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("([a-z][a-z0-9_]*(?:\\.[a-z0-9_]+)+)/").matcher(part);
            if (m.find()) return m.group(1);
        }
        return null;
    }
    /** width of the big video box (for the time bar's check) */
    private static volatile int pipBigW;
    /** is the picture-in-picture window still there and big? (the time bar goes when not) */
    static boolean pipStillBig(String list) {
        int id = pinnedStack(list);
        if (id < 0) return false;
        int[] b = pipBounds(list, id);
        return b == null || pipBigW <= 0 || b[2] - b[0] >= pipBigW * 8 / 10;
    }
    /** (Air 2026-12-09) the video is big over Info + Engine: Ghost Race (if running) to the small window on the right,
     *  every time, not only the first time the video is made big; and the time bar under the video */
    private void pipIsBig(int[] a, int barH, String pkg) {
        runOnUiThread(() -> {
            if (engineHost != null && engineHost.ghostOpen())
                try { sendBroadcast(new Intent(GhostActivity.ACTION_MOVE).setPackage(getPackageName()).putExtra("music", true)); } catch (Throwable ignored) { }
            // (Air 2026-12-09) the bar floats over the bottom of the video, hides after 5 s, a tap brings it back
            PipBar.show(this, a[0] + Ui.dp(this, 8), a[1] + a[3] - barH - Ui.dp(this, 8), a[2] - Ui.dp(this, 16), barH, pkg, theme);
        });
    }
    /** big = over Info + Engine; small = a third of that, top right of it.
     *  byVoice: also when it was done already */
    void pipResize(boolean big, boolean byVoice) {
        final int[] a = ghostArea();
        if (a == null) return;
        final int barH = Ui.dp(this, PipBar.HEIGHT_DP);
        pipBigW = a[2];
        new Thread(() -> {
            try {
                String list = Updater.adbShell(this, "am stack list");
                int id = pinnedStack(list);
                if (id < 0) { runOnUiThread(PipBar::hide); if (byVoice) pipSay("Video window: no small (picture-in-picture) window found"); return; }
                String pkg = pipPackage(list, id);
                // (Air 2026-12-08: "it worked once, then not again") Android reuses the same window each time, so it is
                // judged by its real size: small = made big (unless you asked for small by voice and it is still that size)
                int[] now = pipBounds(list, id);
                if (!byVoice) {
                    // already big (the full box: the time bar floats over it): just Ghost Race to the right + the bar
                    if (now != null && now[2] - now[0] >= a[2] * 8 / 10 && now[3] >= a[1] + a[3] - 4) { pipIsBig(a, barH, pkg); return; }
                    if (now != null && java.util.Arrays.equals(now, pipAskedSmall)) return;   // you asked for it small
                }
                int l, t, r, b;
                if (big) { l = a[0]; t = a[1]; r = a[0] + a[2]; b = a[1] + a[3]; }   // as big as it goes (Air 2026-12-09)
                else { int w = a[2] * 2 / 5, h = w * 9 / 16; r = a[0] + a[2]; l = r - w; t = a[1]; b = t + h; }
                String rect = l + " " + t + " " + r + " " + b;   // this car's Android wants 4 numbers, not "l,t,r,b"
                // two ways: the plain resize, then the animated one (the car may take one and not the other)
                String out = Updater.adbShell(this, "am stack resize " + id + " " + rect + " 2>&1; sleep 1; am stack info " + id + " 2>&1 | head -2");
                if (!out.contains("[" + l + "," + t + "]")) out += "\n" + Updater.adbShell(this, "am stack resize-animated " + id + " " + rect + " 2>&1; sleep 1; am stack info " + id + " 2>&1 | head -2");
                boolean ok = out.contains("[" + l + "," + t + "]");
                pipAskedSmall = !big && ok ? new int[]{l, t, r, b} : null;
                pipSay("Video window " + (ok ? "made " + (big ? "big" : "small") : "not changed (the car refused): " + out.replaceAll("\\s+", " ").trim()
                        .substring(0, Math.min(160, out.replaceAll("\\s+", " ").trim().length()))));
                if (ok && big) pipIsBig(a, barH, pkg);
                else if (ok) runOnUiThread(PipBar::hide);
            } catch (Throwable e) { pipSay("Video window: couldn't reach the car's ADB (" + e.getClass().getSimpleName() + ")"); }
        }, "natee-pip").start();
    }

    /** Ghost Race back on top after the song video opened, moved to the right (2026-12-08) */
    void ghostBack() {
        if (engineHost == null || !engineHost.ghostOpen()) return;
        try { sendBroadcast(new Intent(GhostActivity.ACTION_MOVE).setPackage(getPackageName()).putExtra("music", true)); } catch (Throwable ignored) { }
        engineHost.reshowGhost();
    }

    @Override public void settingsClosed() {
        if (!settingsOpen) return;
        settingsOpen = false;
        if (engineHost != null) engineHost.reshowGhost();
    }

    @Override public void rebuild() {
        MusicCard.closeBig();
        for (Panel p : panels) if (p != null) p.setActive(false);
        theme = effectiveTheme();
        if (engineHost != null) engineHost.setTheme(theme);
        Theme th = theme;
        getWindow().setStatusBarColor(th.bg);
        getWindow().setNavigationBarColor(th.bg);

        // (user, 2026-11-13) the trip window (right) reaches the bottom of the screen; the other two windows
        // and the graph share the rest: [ [info | engine] over [graph] ] [trip]
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(th.bg);
        int pad = Ui.dp(this, 10);
        root.setPadding(pad, Ui.dp(this, 4), pad, Ui.dp(this, 6));
        LinearLayout side = new LinearLayout(this);
        side.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        side.addView(row, new LinearLayout.LayoutParams(-1, 0, 1f));
        panels[0] = new DrivePanel(this, th, prefs, settingsButton(th));
        ((DrivePanel) panels[0]).setRouteOpener(() -> { routeOpen = true; showRoute(); });
        // (Air 2026-12-22) History + Map: the days on the right and today's route in the middle; a tapped day goes on the map
        ((DrivePanel) panels[0]).setHistoryOpener(() -> { historyOpen = true; historyDay = null; showHistory(); });
        panels[1] = new EnginePanel(engineHost(), th);
        panels[2] = new InfoPanel(this, th, prefs);
        // Ghost Race open: it fills the left + middle windows; the right window and the graph stay
        // (user, 2026-11-12).
        boolean wide = engineHost().ghostOpen() && !engineHost().ghostInWindow();
        // Window order: Info left and ChatGPT/energy right by default (user, 2026-11-10); swappable in Settings.
        int[] order = prefs.infoLeft() ? new int[]{2, 1, 0} : new int[]{0, 1, 2};
        winOrder = order;
        for (int i = 0; i < 3; i++) {
            frames[i] = new LinearLayout(this);
            frames[i].setOrientation(LinearLayout.VERTICAL);
            frames[i].setBackground(Ui.round(i == 1 ? th.eng : th.panel, th.line, 20, this));
            frames[i].setClipToOutline(true);
            bodies[i] = new FrameLayout(this);
            bodies[i].addView(panels[i].view(), new FrameLayout.LayoutParams(-1, -1));
            frames[i].addView(bodies[i], new LinearLayout.LayoutParams(-1, -1));
        }
        boolean first = true;
        for (int i : order) {
            if (i == 0) continue;           // the trip window has the full height (added below)
            if (wide && i == 2) continue;   // Info is hidden under Ghost Race
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, wide && i == 1 ? 2.03f : 1f);
            if (!first) lp.leftMargin = Ui.dp(this, 10);
            first = false;
            row.addView(frames[i], lp);
        }
        // remember where the Engine Sound window is: the Natee chat box opens there, the same size (Air 2026-11-22)
        if (!wide) frames[1].addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (v.getWidth() <= 0) return;
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            getSharedPreferences("chat_box", MODE_PRIVATE).edit().putInt("x", loc[0]).putInt("y", loc[1])
                    .putInt("w", v.getWidth()).putInt("h", v.getHeight()).apply();
        });
        // (Air 2026-11-28) the AI box can also sit over the Info window: its place is kept too ("1" = Info, "2" = Engine Sound)
        if (!wide) frames[2].addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (v.getWidth() <= 0) return;
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            getSharedPreferences("chat_box", MODE_PRIVATE).edit().putInt("x1", loc[0]).putInt("y1", loc[1])
                    .putInt("w1", v.getWidth()).putInt("h1", v.getHeight()).apply();
        });
        engineHost().addGhostClose(th);
        if (routeOpen && !wide) showRoute();   // stays open across a theme change
        if (historyOpen) showHistory();   // its day map comes back with it
        turnCam.attach(bodies[1], th);

        FrameLayout graphBox = new FrameLayout(this);
        graphBox.setBackground(Ui.round(th.eng, th.line, 20, this));
        graphBox.setPadding(Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 2));
        graphBox.addView(new TripGraph(this, th), new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-1, Ui.dp(this, 132));
        glp.topMargin = Ui.dp(this, 8);
        side.addView(graphBox, glp);
        boolean tripRight = order[2] == 0;
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, -1, wide ? 2.03f : 2.03f);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -1, 1f);
        if (tripRight) { tp.leftMargin = Ui.dp(this, 10); root.addView(side, sp); root.addView(frames[0], tp); }
        else { sp.leftMargin = Ui.dp(this, 10); root.addView(frames[0], tp); root.addView(side, sp); }   // the graph stays across the bottom with Ghost Race open too (user, 2026-11-12)

        setContentView(root);
        for (int i = 0; i < 3; i++) panels[i].onCar(CarData.get(this).last());
        // also while Ghost Race's window is on top (the launcher is paused but the right window is visible):
        // a theme change rebuilt the panels and they stayed empty until Ghost Race closed (2026-11-12)
        if (resumed || engineHost().ghostInWindow()) for (Panel p : panels) p.setActive(true);
        sendTheme();
    }

    // Driving history: covers the right window (the Today card opens it); ✕ closes it
    private boolean historyOpen;
    private HistoryOverlay history;
    private String historyDay;   // the day History shows on the map (null = today)
    private void showHistory() {
        if (history != null && history.getParent() != null) ((android.view.ViewGroup) history.getParent()).removeView(history);
        history = new HistoryOverlay(this, theme, () -> {
            historyOpen = false;
            if (history != null && history.getParent() != null) ((android.view.ViewGroup) history.getParent()).removeView(history);
            history = null;
            closeRoute();   // the map goes with it
        }, day -> { historyDay = day; showHistoryMap(); }, historyDay);
        bodies[0].addView(history, new FrameLayout.LayoutParams(-1, -1));
        showHistoryMap();
    }

    /** the day History has chosen, on the map in the middle window (its ✕ closes only the map) */
    private void showHistoryMap() {
        if (bodies[1] == null || (engineHost().ghostOpen() && !engineHost().ghostInWindow())) return;   // big Ghost Race covers the middle window
        if (route != null && route.getParent() != null) ((android.view.ViewGroup) route.getParent()).removeView(route);
        routeOpen = false;   // not the Every day Map list: History brings this one back
        route = new RouteOverlay(this, theme, this::closeRoute, historyDay, null);
        bodies[1].addView(route, new FrameLayout.LayoutParams(-1, -1));
    }

    // Today's route map: covers the middle window (Engine Sound keeps playing underneath); ✕ closes it
    private boolean routeOpen;
    private android.view.View route;
    private void showRoute() {   // "Every day Map": the months / days list first (Air 2026-11-23)
        if (route != null && route.getParent() != null) ((android.view.ViewGroup) route.getParent()).removeView(route);
        route = new MapDaysOverlay(this, theme, this::closeRoute, this::showRouteDay);
        bodies[1].addView(route, new FrameLayout.LayoutParams(-1, -1));
    }

    private void showRouteDay(String day) {
        if (route != null && route.getParent() != null) ((android.view.ViewGroup) route.getParent()).removeView(route);
        route = new RouteOverlay(this, theme, this::closeRoute, day, this::showRoute);
        bodies[1].addView(route, new FrameLayout.LayoutParams(-1, -1));
    }

    private void closeRoute() {
        routeOpen = false;
        if (route != null && route.getParent() != null) ((android.view.ViewGroup) route.getParent()).removeView(route);
        route = null;
    }

    /** (Air 2026-12-22) the ⚙ button on its own at the right end of the Limit / Battery left row. The Theme ▾ button
     *  went: the colours are in Settings → Screen. */
    private View settingsButton(Theme th) {
        // (Air 2026-11-26) a newer version on GitHub: the ⚙ button shows ⬆ (Settings → About installs it)
        android.widget.Button settings = Ui.chip(this, (updateAvailable > 0 ? "⚙⬆" : "⚙") + (CarCare.anyDue(this) ? "🔧" : ""), updateAvailable > 0, th, v -> openSettings());   // 🔧: car care due
        settings.setContentDescription("Settings");
        settings.setTextSize(updateAvailable > 0 || CarCare.anyDue(this) ? 13 : 20);
        settings.setMinHeight(0); settings.setMinimumHeight(0); settings.setMinWidth(0); settings.setMinimumWidth(0);
        settings.setPadding(0, 0, 0, 0);
        return settings;
    }

    private android.graphics.drawable.Drawable rainbow(int radiusDp) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR, new int[]{0xFFFF0000, 0xFFFFA500, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF, 0xFF0000FF, 0xFFFF00FF});
        g.setCornerRadius(Ui.dp(this, radiusDp));
        return g;
    }

    private void themeMenu(View anchor, Theme th) {
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setBackground(Ui.round(th.chip, th.line, 14, this));
        final android.widget.PopupWindow[] pw = new android.widget.PopupWindow[1];
        java.util.List<Object[]> items = new java.util.ArrayList<>();
        for (Theme t : Theme.values()) items.add(new Object[]{t, t.label(), !prefs.themeAmbient() && prefs.theme() == t});
        for (Object[] it : items) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 18), Ui.dp(this, 10));
            if ((Boolean) it[2]) row.setBackgroundColor(th.line);
            View d = new View(this);
            d.setBackground(it[0] == null ? rainbow(9) : Ui.round(((Theme) it[0]).swatch(), th.line, 9, this));
            row.addView(d, new LinearLayout.LayoutParams(Ui.dp(this, 18), Ui.dp(this, 18)));
            row.addView(Ui.text(this, "   " + it[1] + ((Boolean) it[2] ? "  ✓" : ""), 16, th.text, false));
            final Theme t = (Theme) it[0];
            row.setOnClickListener(v -> {
                pw[0].dismiss();
                if (t == null) prefs.setThemeAmbient(true); else prefs.setTheme(t);
                rebuild();
            });
            list.addView(row);
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(list);
        pw[0] = new android.widget.PopupWindow(sv, Ui.dp(this, 260), Math.min(Ui.dp(this, 440), getWindow().getDecorView().getHeight() - Ui.dp(this, 40)), true);
        pw[0].setOutsideTouchable(true);
        pw[0].setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
        pw[0].showAsDropDown(anchor);
    }

    @Override protected void onResume() {
        super.onResume();
        // Ghost Race keeps running in its own window (it only ends with its ■ Stop): show it again on top
        if (engineHost != null) { engineHost.setForeground(true); if (!settingsOpen) getWindow().getDecorView().post(engineHost::reshowGhost); }
        // a video app just went into its small picture-in-picture window: make it big over Info + Engine (once per window)
        // (Air 2026-12-08: "it works when Ghost Race is not open") Ghost Race comes back on top right away, so the
        // launcher is no longer "in front" a moment later: it still counts when Ghost Race is showing over it
        for (int ms : new int[]{1500, 4000})
            getWindow().getDecorView().postDelayed(() -> { if ((resumed || engineHost().ghostInWindow()) && prefs.pipBig()) pipResize(true, false); }, ms);
        resumed = true;
        CarData.get(this).addListener(this);
        turnCam.setAllowed(true);
        for (Panel p : panels) if (p != null) p.setActive(true);
        sendTheme();
    }

    @Override protected void onPause() {
        super.onPause();
        if (engineHost != null) engineHost.setForeground(false);   // keep the engine sound going
        resumed = false;
        // (Air 2026-12-12: right window froze while driving until Home was pressed) the launcher is "paused" whenever
        // any other window is on top of it: Ghost Race's window, a picture-in-picture or big video, GBox... but the
        // right window and graph are still on screen. They now stay live while the launcher can be seen at all, and
        // only stop in onStop (the launcher fully covered). Before, they only stayed live for one Ghost Race case.
        turnCam.setAllowed(false);
        feed.stop();
    }

    @Override protected void onStart() {
        super.onStart();
        CarData.get(this).addListener(this);
        for (Panel p : panels) if (p != null) p.setActive(true);
    }

    @Override protected void onStop() {
        super.onStop();
        CarData.get(this).removeListener(this);
        for (Panel p : panels) if (p != null) p.setActive(false);
    }

    private int lastGear = -1;

    @Override public void onCar(CarData.State s) {
        // (Air 2026-12-05) battery low warning, and the Car care pop-up when the car is started (in P)
        try {
            Popups.battery(this, s);
            boolean started = s.at > 0 && (lastCarAt == 0 || s.at - lastCarAt > 10 * 60_000L || (lastPowerLv >= 0 && lastPowerLv < 2 && s.powerLevel >= 2));
            if (s.at > 0) lastCarAt = s.at;
            if (s.powerLevel >= 0) lastPowerLv = s.powerLevel;
            if (started) careCheckAt = System.currentTimeMillis() + 4000;   // a moment after start, once the readings settle
            if (careCheckAt > 0 && System.currentTimeMillis() >= careCheckAt) { careCheckAt = 0; if (s.parked()) Popups.careOnStart(this); }
            if (!Double.isNaN(s.speedKmh) && s.speedKmh > 5) Popups.hideCare(this);   // never while driving
        } catch (Throwable ignored) { }
        // Where I parked: remember the spot whenever the car goes into P
        boolean nowP = s.gear == 0 || s.gear == 1;
        if (nowP && lastGear > 1) {
            android.location.Location loc = Places.last(this);
            if (loc != null) prefs.setParked(loc.getLatitude(), loc.getLongitude(), System.currentTimeMillis());
            // (Air 2026-12-05) trip score when parking after 2 km or more (once per trip stretch), and car care reminders
            try {
                TripScore.Result r = TripScore.compute(this);
                TripEnergy te = TripEnergy.get(this);
                if (r != null && (te.startedAt != scoredTrip || te.km - scoredKm >= 2)) {
                    scoredTrip = te.startedAt; scoredKm = te.km;
                    TripScore.save(this, r);
                    if (bodies[0] != null) TripScore.show(this, theme, bodies[0], r);
                }
                CarCare.parkCheck(this);
            } catch (Throwable ignored) { }
        }
        if (s.gear >= 0) lastGear = s.gear;
        if (prefs.screenByState()) {   // gear or door changed: new screen colour
            int g = Ambient.slot(s.gear);
            boolean door = false;
            for (int d = 1; d < s.doorOpen.length; d++) door |= s.doorOpen[d];
            boolean changed = (g >= 0 && g != stateGear) || door != doorOpenNow;
            if (g >= 0) stateGear = g;
            doorOpenNow = door;
            if (changed && effectiveTheme() != theme) { rebuild(); return; }
        }
        // Auto Sport: black-red above the set speed, back 10 km/h below it
        if (prefs.autoSport() && !Double.isNaN(s.speedKmh)) {
            boolean want = sportOn ? s.speedKmh > prefs.autoSportKmh() - 10 : s.speedKmh > prefs.autoSportKmh();
            if (want != sportOn) { sportOn = want; rebuild(); return; }
        } else if (sportOn) { sportOn = false; rebuild(); return; }
        // (turn camera listens to the car itself, also while other apps are in front)
        for (Panel p : panels) if (p != null) p.onCar(s);
    }

    /** Tell Engine Sound which colours to use (it switches live, even in the background). */
    private void sendTheme() {
        Intent i = new Intent(ACTION_THEME).setPackage(Prefs.ENGINE_PKG);
        i.putExtra("theme", theme == Theme.RED ? "red" : theme == Theme.WHITE ? "white" : "blue");
        sendBroadcast(i);
    }

    @Override public void log(String s) {
        runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_SHORT).show());
    }

    /** Update download: a small window with a bar, % and MB (Air 2026-11-23). */
    private android.app.AlertDialog updDlg;
    private android.widget.ProgressBar updBar;
    private TextView updText;
    @Override public void progress(int pct, String text) {
        runOnUiThread(() -> {
            if (pct < 0) { if (updDlg != null) updDlg.dismiss(); updDlg = null; return; }
            if (updDlg == null) {
                LinearLayout box = new LinearLayout(this);
                box.setOrientation(LinearLayout.VERTICAL);
                int p = Ui.dp(this, 20);
                box.setPadding(p, p, p, p);
                updText = Ui.text(this, "", 15, theme.text, false);
                box.addView(updText);
                updBar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
                updBar.setMax(100);
                LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, Ui.dp(this, 16));
                bl.topMargin = Ui.dp(this, 12);
                box.addView(updBar, bl);
                updDlg = new android.app.AlertDialog.Builder(this).setTitle("Updating NATEE Launcher").setView(box)
                        .setPositiveButton("Hide", null).show();
            }
            updBar.setProgress(pct);
            updText.setText(text);
        });
    }
}
