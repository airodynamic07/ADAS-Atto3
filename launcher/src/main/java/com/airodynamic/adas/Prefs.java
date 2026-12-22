package com.airodynamic.adas;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Saved settings. Rule 3: never reset on update — every value has a default that is
 * only used when nothing was saved yet; nothing here ever clears what the user set.
 */
public final class Prefs {
    /** Built-in panels a window can show. Apps are stored as their package name. */
    public static final String ADAS = "@adas", ENGINE = "@engine", INFO = "@info";
    public static final String[] DEFAULT_PANEL = {ADAS, ENGINE, INFO};
    public static final String ENGINE_PKG = "com.air.atto3sound";

    private final SharedPreferences p;

    public Prefs(Context c) { p = c.getSharedPreferences("adas_launcher", Context.MODE_PRIVATE); }
    /** Ghost Race map resolution: 100, 85 or 75 %. Only the map picture gets fewer pixels; buttons and text keep their
     *  size (Air 2026-12-15). Applies the next time Ghost Race opens. */
    public int ghostScale() { int s = p.getInt("ghostScale", 100); return s == 85 || s == 75 ? s : 100; }
    public void setGhostScale(int s) { p.edit().putInt("ghostScale", s).apply(); }
    /** (Air 2026-12-14) navigation tilt capped at 30° (Ghost Race itself offers 42° / 55°): fewer map pieces at speed */
    public boolean ghostTilt30() { return p.getBoolean("ghostTilt30", false); }
    public void setGhostTilt30(boolean b) { p.edit().putBoolean("ghostTilt30", b).apply(); }
    public android.content.SharedPreferences sp() { return p; }
    /** (2026-12-08) Netflix / YouTube picture-in-picture made big over Info + Engine by itself */
    public boolean pipBig() { return p.getBoolean("pipBig", true); }
    public void setPipBig(boolean on) { p.edit().putBoolean("pipBig", on).apply(); }

    public Theme theme() {
        try { return Theme.valueOf(p.getString("theme", Theme.BLUE.name())); } catch (Exception e) { return Theme.BLUE; }
    }
    public void setTheme(Theme t) { p.edit().putString("theme", t.name()).putBoolean("themeAmbient", false).apply(); }
    /** "Match ambient light" (Air 2026-11-26): the theme follows the ambient light's colour */
    public boolean themeAmbient() { return false; }   // (Air 2026-11-27) "match ambient light" removed
    /** (Air 2026-11-27) the screen colour for P / R / N / D, Auto Sport and a door open; "" = the normal theme */
    public static final String[] SCREEN_STATES = {"P", "R", "N", "D", "SPORT", "DOOR"};
    public int aiMemoryDays() { return p.getInt("aiMemoryDays", 1); }
    public void setAiMemoryDays(int d) { p.edit().putInt("aiMemoryDays", d).apply(); }
    public boolean screenByState() { return p.getBoolean("screenByState", false); }
    public void setScreenByState(boolean b) { p.edit().putBoolean("screenByState", b).apply(); }
    public String screenTheme(String state) { return p.getString("screenTh_" + state, state.equals("SPORT") ? "RED" : ""); }
    public void setScreenTheme(String state, String theme) { p.edit().putString("screenTh_" + state, theme).apply(); }
    public void setThemeAmbient(boolean on) { p.edit().putBoolean("themeAmbient", on).apply(); }

    public boolean autoSport() { return p.getBoolean("autoSport", true); }
    public void setAutoSport(boolean on) { p.edit().putBoolean("autoSport", on).apply(); }
    public int autoSportKmh() { return p.getInt("autoSportKmh", 120); }
    public void setAutoSportKmh(int v) { p.edit().putInt("autoSportKmh", v).apply(); }

    public boolean turnCamera() { return p.getBoolean("turnCam", true); }
    public void setTurnCamera(boolean on) { p.edit().putBoolean("turnCam", on).apply(); }
    public int turnCameraReturnSec() { return p.getInt("turnCamReturn", 3); }
    public void setTurnCameraReturnSec(int s) { p.edit().putInt("turnCamReturn", s).apply(); }

    public int speedLimit() { return p.getInt("speedLimit", 100); }
    public void setSpeedLimit(int v) { p.edit().putInt("speedLimit", v).apply(); }
    public boolean speedVoice() { return p.getBoolean("speedVoice", true); }
    /** "Hey Natee chat" (Gemini voice chat, user 2026-11-21): on/off, the user's own API key (stays on the head unit), voice, language. */
    /** (Air 2026-12-09) wake word listening on/off: off = she wakes only with the steering wheel's mic button */
    public boolean wakeOn() { return p.getBoolean("wakeOn", true); }
    public void setWakeOn(boolean on) { p.edit().putBoolean("wakeOn", on).apply(); }
    public boolean aiChat() { return p.getBoolean("aiChat", false); }
    public void setAiChat(boolean on) { p.edit().putBoolean("aiChat", on).apply(); }
    public String aiKey() { return p.getString("aiKey", "").trim(); }
    public void setAiKey(String k) { p.edit().putString("aiKey", k == null ? "" : k.trim()).apply(); }
    /** (Air 2026-12-03) the Gemini voice model chosen in Settings ("" = the launcher's own choice) */
    public String aiModel() { return p.getString("aiModel", ""); }
    public void setAiModel(String m) { p.edit().putString("aiModel", m).apply(); }
    public String aiVoice() { return p.getString("aiVoice", "Aoede"); }
    public void setAiVoice(String v) { p.edit().putString("aiVoice", v).apply(); }
    public String aiLang() { return p.getString("aiLang", "auto"); }
    public void setAiLang(String l) { p.edit().putString("aiLang", l).apply(); }
    /** The assistant's name = the wake word: two words, typed in Settings (Air 2026-11-23); default Harley Quinn */
    public String aiName1() { return p.getString("aiName1", "harley"); }
    public String aiName2() { return p.getString("aiName2", "quinn"); }
    public void setAiName(String a, String b) { p.edit().putString("aiName1", a).putString("aiName2", b).apply(); }
    /** the two English words that wake the assistant (the offline listener only knows English words) */
    /** wake word strictness in % (85-100) */
    public int wakeConf() { return p.getInt("wakeConf3", 85); }   // (2026-11-28) 85 again: with the decoy words 95 was too hard
    public void setWakeConf(int v) { p.edit().putInt("wakeConf3", v).apply(); }
    public String wakeWord() { return aiName2().isEmpty() ? cap(aiName1()) : cap(aiName1()) + " " + cap(aiName2()); }
    /** (Air 2026-11-24: "I can't type a Thai name") the name she uses, in any language; empty = the wake word */
    public String aiDisplay() { return p.getString("aiDisplay", ""); }
    public void setAiDisplay(String n) { p.edit().putString("aiDisplay", n).apply(); }
    public String aiName() { return aiDisplay().isEmpty() ? wakeWord() : aiDisplay(); }
    private static String cap(String w) { return w.isEmpty() ? w : Character.toUpperCase(w.charAt(0)) + w.substring(1); }

    public void setSpeedVoice(boolean on) { p.edit().putBoolean("speedVoice", on).apply(); }

    /** Graph moving average in metres for the speed / power line: 0 = real time, 100…500; default 200 (user, 2026-11-12). */
    /** bottom graph: false = last 20 km, true = the whole trip ("zoom extend", Air 2026-11-26) */
    /** bottom graph width in km (Air 2026-11-26: "set the graph to whatever km I want"), default 20 */
    /** (Air 2026-12-01) My range: how many km back it looks, and how many km ahead are expected to be driven like the
     *  latest 5 km (defaults 20 and 5) */
    /** (Air 2026-12-05) prices for the charging log and the trip cost, ฿ per kWh, and the petrol car to compare with */
    /** (Air 2026-12-05) battery low warning: levels (%), beep, voice */
    public java.util.Set<Integer> battLevels() {
        java.util.Set<Integer> out = new java.util.TreeSet<>(java.util.Collections.reverseOrder());
        for (String x : p.getString("battLevels", "20,10").split(",")) try { if (!x.isEmpty()) out.add(Integer.parseInt(x)); } catch (Exception ignored) { }
        return out;
    }
    public void setBattLevels(java.util.Set<Integer> l) { StringBuilder b = new StringBuilder(); for (int v : l) b.append(b.length() > 0 ? "," : "").append(v); p.edit().putString("battLevels", b.toString()).apply(); }
    /** (Air 2026-12-06) how far the music goes down while the assistant speaks, dB (her voice is raised back by about the same) */
    public int duckSpeakDb() { return p.getInt("duckSpeakDb2", 10); }   // (2026-12-06) 10 dB: fully made up by her voice boost
    public void setDuckSpeakDb(int v) { p.edit().putInt("duckSpeakDb2", v).apply(); }
    public boolean battBeep() { return p.getBoolean("battBeep", true); }
    public void setBattBeep(boolean b) { p.edit().putBoolean("battBeep", b).apply(); }
    public boolean battVoice() { return p.getBoolean("battVoice", false); }
    public void setBattVoice(boolean b) { p.edit().putBoolean("battVoice", b).apply(); }
    public float priceHome() { return p.getFloat("priceHome", 2.5f); }
    public float priceFast() { return p.getFloat("priceFast", 8f); }
    public float petrolKmL() { return p.getFloat("petrolKmL", 15f); }
    public float petrolPrice() { return p.getFloat("petrolPrice", 36f); }
    public void setPrice(String key, float v) { p.edit().putFloat(key, v).apply(); }
    /** (Air 2026-12-22) the money sign shown everywhere (฿ until changed: Bht, USD, NZD or anything typed) */
    public String currency() { String s = p.getString("currency", "฿").trim(); return s.isEmpty() ? "฿" : s; }
    public void setCurrency(String s) { p.edit().putString("currency", s == null ? "" : s.trim()).apply(); }
    /** amount with the money sign: "฿9.60", "Bht 9.60", "NZD 163" (2 decimals under 100) */
    public String money(double v) {
        String cur = currency();
        String n = Math.abs(v) < 100 ? String.format(java.util.Locale.US, "%.2f", v) : String.format(java.util.Locale.US, "%,.0f", v);
        return cur.length() == 1 ? cur + n : cur + " " + n;
    }
    /** the Cost card's view: 0 this trip, 1 today, 2 charge to charge */
    public int costMode() { return p.getInt("costMode", 0); }
    public void setCostMode(int m) { p.edit().putInt("costMode", Math.max(0, Math.min(2, m))).apply(); }
    public int myPastKm() { return p.getInt("myPastKm2", 20); }   // default 20 km (Air 2026-12-01)
    public void setMyPastKm(int v) { p.edit().putInt("myPastKm2", v).apply(); }
    public int myAheadKm() { return p.getInt("myAheadKm", 5); }
    public void setMyAheadKm(int v) { p.edit().putInt("myAheadKm", v).apply(); }
    public int graphKm() { return p.getInt("graphKm", 20); }
    public void setGraphKm(int km) { p.edit().putInt("graphKm", Math.max(2, Math.min(400, km))).apply(); }
    public boolean graphWhole() { return p.getBoolean("graphWhole", false); }
    public void setGraphWhole(boolean b) { p.edit().putBoolean("graphWhole", b).apply(); }
    /** the AI chat closes by itself when quiet (Air 2026-11-26: "don't auto close") */
    // (Air 2026-11-27) back to closing by itself 10 s after the answer: today's talk is remembered anyway
    /** (Air 2026-11-28) AI box mode, remembered: "normal", "listen" (keep listening) or "translate" */
    public String aiMode() { return p.getString("aiMode", "normal"); }
    public void setAiMode(String m) { p.edit().putString("aiMode", m).apply(); }
    /** translate mode's two languages, "English|Thai" ("" = not chosen yet) */
    public String trPair() { return p.getString("trPair", ""); }
    public void setTrPair(String a, String b) { p.edit().putString("trPair", a + "|" + b).apply(); }
    /** which window the AI box sits over: 2 = the Engine Sound window (as before), 1 = the Info window */
    public int aiSlot() { return p.getInt("aiSlot", 2); }
    public void setAiSlot(int s) { p.edit().putInt("aiSlot", s).apply(); }
    public boolean aiAutoClose() { return p.getBoolean("aiAutoClose2", true); }
    public void setAiAutoClose(boolean b) { p.edit().putBoolean("aiAutoClose2", b).apply(); }
    public int smoothSpeed() { return p.getInt("smoothSpeed", 200); }
    public void setSmoothSpeed(int m) { p.edit().putInt("smoothSpeed", m).apply(); }
    public int smoothPower() { return p.getInt("smoothPower", 200); }
    public void setSmoothPower(int m) { p.edit().putInt("smoothPower", m).apply(); }

    /** Ghost Race size in its window, percent of normal (60–150, default 100) (user, 2026-11-12). */
    public int ghostZoom() { return p.getInt("ghostZoom", 100); }
    public void setGhostZoom(int z) { p.edit().putInt("ghostZoom", Math.max(60, Math.min(150, z))).apply(); }

    /** Side camera close-up height: 0 low, 1 middle, 2 high (default, 2026-11-12). */
    public int sideCamUp() { return p.getInt("sideCamUp", 2); }
    public void setSideCamUp(int u) { p.edit().putInt("sideCamUp", u).apply(); }

    /** The DRL reading found in Settings ("device|method|arg") and its ON value. */
    public static String drlKey(android.content.Context c) { return c.getSharedPreferences("adas_launcher", 0).getString("drlKey", ""); }
    public static int drlOn(android.content.Context c) { return c.getSharedPreferences("adas_launcher", 0).getInt("drlOn", 1); }
    public static void setDrl(android.content.Context c, String key, int on) { c.getSharedPreferences("adas_launcher", 0).edit().putString("drlKey", key).putInt("drlOn", on).apply(); }

    /** The song's video may play while driving, in the left window, for the passenger (user, 2026-11-13). Default on. */
    public boolean videoWhileDriving() { return p.getBoolean("videoDriving", true); }
    public void setVideoWhileDriving(boolean on) { p.edit().putBoolean("videoDriving", on).apply(); }

    /** Tyre pressure unit: "psi" (default), "bar" or "kpa". */
    public String tyreUnit() { return p.getString("tyreUnit", "psi"); }
    public void setTyreUnit(String u) { p.edit().putString("tyreUnit", u).apply(); }

    /** Next service odometer reading in km; 0 = not set yet. */
    public int serviceAtKm() { return p.getInt("serviceAtKm", 0); }
    public void setServiceAtKm(int km) { p.edit().putInt("serviceAtKm", km).apply(); }

    /** Where the car was last put into P. */
    public double parkedLat() { return Double.longBitsToDouble(p.getLong("parkLat", Double.doubleToLongBits(Double.NaN))); }
    public double parkedLng() { return Double.longBitsToDouble(p.getLong("parkLng", Double.doubleToLongBits(Double.NaN))); }
    public long parkedAt() { return p.getLong("parkAt", 0); }
    public void setParked(double lat, double lng, long at) {
        p.edit().putLong("parkLat", Double.doubleToLongBits(lat)).putLong("parkLng", Double.doubleToLongBits(lng)).putLong("parkAt", at).apply();
    }

    /** Window order after swapping: which default panel sits in window i. */
    public String defaultPanel(int win) { return p.getString("win" + win + ".default", DEFAULT_PANEL[win]); }
    public void setDefaultPanel(int win, String v) { p.edit().putString("win" + win + ".default", v).apply(); }

    /** The 3 quick-app buttons of a window. */
    public String slot(int win, int i) {
        String def;
        switch (win) {
            case 0: def = new String[]{ADAS, "com.gbox.com.google.android.apps.maps", "com.waze"}[i]; break;
            case 1: def = new String[]{ENGINE, "com.gbox.com.google.android.youtube", "com.gbox.com.spotify.music"}[i]; break;
            default: def = new String[]{INFO, "com.byd.bluetoothcall", "com.byd.mediacenter"}[i]; break;   // label shown as "Media"
        }
        return p.getString("win" + win + ".slot" + i, def);
    }
    public void setSlot(int win, int i, String v) { p.edit().putString("win" + win + ".slot" + i, v).apply(); }

    // Ambient light by gear (off until switched on). Colour numbers are the car's own (unknown palette: try them).
    public static final String[] GEARS = {"P", "R", "N", "D"};
    private static final int[] GEAR_COLOUR = {10, 1, 20, 25};
    public boolean ambientGear() { return p.getBoolean("ambGear", false); }
    public void setAmbientGear(boolean on) { p.edit().putBoolean("ambGear", on).apply(); }
    public int ambientColour(int g) { return p.getInt("ambCol" + GEARS[g], GEAR_COLOUR[g]); }
    public void setAmbientColour(int g, int v) { p.edit().putInt("ambCol" + GEARS[g], v).apply(); }
    /** 0 Solid, 1 Breathe, 2 Flash */
    public int ambientStyle() { return p.getInt("ambStyle", 0); }
    public void setAmbientStyle(int v) { p.edit().putInt("ambStyle", v).apply(); }
    /** Left/Right cameras: close-up of the side looking back (like Kinex) instead of the whole fisheye. */
    public boolean sideCloseUp() { return p.getBoolean("sideCloseUp", true); }
    public void setSideCloseUp(boolean on) { p.edit().putBoolean("sideCloseUp", on).apply(); }

    /**
     * App shortcuts in the ChatGPT box (user adds with +, removes by press-and-hold).
     * Starts from the apps the user had put on the old window bars, so nothing is lost.
     */
    public java.util.List<String> shortcuts(Context c) {
        String v = p.getString("shortcuts", null);
        java.util.List<String> out = new java.util.ArrayList<>();
        if (v != null) {
            for (String s : v.split(",")) if (!s.isEmpty()) out.add(s);
            return out;
        }
        for (int w = 0; w < 3; w++) for (int i = 0; i < 3; i++) {
            String s = slot(w, i);
            if (!s.startsWith("@") && !out.contains(s) && Apps.installed(c, s)) out.add(s);
        }
        return out;
    }
    public void setShortcuts(java.util.List<String> list) {
        StringBuilder b = new StringBuilder();
        for (String s : list) { if (b.length() > 0) b.append(','); b.append(s); }
        p.edit().putString("shortcuts", b.toString()).apply();
    }

    /** Ambient light above the red-screen (Auto Sport) speed: on/off (off until switched on), colour. Blinks. */
    public boolean ambientOver() { return p.getBoolean("ambOver", false); }
    public void setAmbientOver(boolean on) { p.edit().putBoolean("ambOver", on).apply(); }
    public int ambientOverColour() { return p.getInt("ambOverCol", 1); }
    public void setAmbientOverColour(int v) { p.edit().putInt("ambOverCol", v).apply(); }

    /** Ambient light while a door is open: on/off (off until switched on), colour. Blinks like over-speed. */
    public boolean ambientDoor() { return p.getBoolean("ambDoor", false); }
    public void setAmbientDoor(boolean on) { p.edit().putBoolean("ambDoor", on).apply(); }
    public int ambientDoorColour() { return p.getInt("ambDoorCol", 1); }
    public void setAmbientDoorColour(int v) { p.edit().putInt("ambDoorCol", v).apply(); }

    /** Info window on the left, ChatGPT/music/energy on the right (default since 2026-11-10). */
    public boolean infoLeft() { return p.getBoolean("infoLeft", true); }
    public void setInfoLeft(boolean v) { p.edit().putBoolean("infoLeft", v).apply(); }

    /** Ghost Race on Firefox's engine (GeckoView) instead of the car's WebView. On by default (2026-11-11). */
    public boolean ghostGecko() { return true; }   // the car's own browser can't show Ghost Race's map: Firefox engine only (2026-11-12)
    public void setGhostGecko(boolean on) { p.edit().putBoolean("ghostGecko", on).apply(); }

    /** Length of the "best stretches" on the trip card, km (user can type it; default 10). */
    public float bestKm() { return p.getFloat("bestKm", 10f); }
    public void setBestKm(float km) { p.edit().putFloat("bestKm", km).apply(); }
    /** "Fastest X km" card: the stretch length in km (user, 2026-11-15), default 10. */
    public float fastKm() { return p.getFloat("fastKm", 10f); }
    public void setFastKm(float km) { p.edit().putFloat("fastKm", km).apply(); }
    /** "Best 0–X km/h": the target speed X (user, 2026-11-15), 30–150, default 100. */
    public int zeroToKmh() { return p.getInt("zeroToKmh", 100); }
    public void setZeroToKmh(int k) { p.edit().putInt("zeroToKmh", k).apply(); }

    /** Assistant box: "gemini" (works in GBox with the user's account, 2026-11-11) or "chatgpt". */
    public String assistant() { return p.getString("assistant", "gemini"); }
    public void setAssistant(String a) { p.edit().putString("assistant", a).apply(); }

    /** App picked for the assistant box by press-and-hold (null = find it by name). */
    public String assistantPkg() { return p.getString("assistantPkg", null); }
    public void setAssistantPkg(String pkg) { p.edit().putString("assistantPkg", pkg).apply(); }
}
