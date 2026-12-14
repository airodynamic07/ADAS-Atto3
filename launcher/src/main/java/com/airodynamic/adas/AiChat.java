package com.airodynamic.adas;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * "Hey Natee chat" (user, 2026-11-21): a voice chat with Google's Gemini (Live API), straight from the launcher, no
 * Gemini app needed. An offline wake-word listener (Vosk, nothing leaves the car) waits for "Harley Quinn" (was "Quinn", before that "hey natee chat"); then a
 * bubble opens over the screen and the voice goes to Gemini, which answers by voice and text. It can read the car's
 * information and change comfort things only (fan, temperature, A/C, cabin light, sunshade: see CarControl), never
 * anything about driving (user's OK for comfort controls, 2026-11-21).
 * Stays open and listening until the wheel mic button is pressed again, ✕, or "close Natee chat" (Air 2026-11-22).
 */
public final class AiChat extends Service {
    private static final int IN_RATE = 16000, OUT_RATE = 24000;
    private static final long QUIET_END_MS = 20_000;
    /** Live models, newest first: if Google refuses one (renamed or retired), the next is tried. */
    private static final String[] MODELS = {
            "models/gemini-2.5-flash-native-audio-preview-09-2025",
            "models/gemini-live-2.5-flash-preview",
            "models/gemini-2.0-flash-live-001"};

    /** the model chosen in Settings first, then the launcher's own list (Air 2026-12-03) */
    private String[] models() {
        String m = prefs.aiModel();
        if (m.isEmpty()) return MODELS;
        java.util.List<String> l = new java.util.ArrayList<>();
        l.add(m.startsWith("models/") ? m : "models/" + m);
        for (String x : MODELS) if (!l.contains(x)) l.add(x);
        return l.toArray(new String[0]);
    }

    static void sync(Context c) {
        Intent i = new Intent(c, AiChat.class);
        try {
            if (new Prefs(c).aiChat()) c.startService(i); else c.stopService(i);
        } catch (Throwable ignored) { }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean alive, speaking;
    static volatile boolean chatting;
    private Thread wakeThread;
    private org.vosk.Model model;
    private Prefs prefs;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        prefs = new Prefs(this);
        control = new CarControl(this);
        alive = true;
        // (Air 2026-11-28: Engine Sound silent) the music volume was left turned down when the launcher closed mid-chat: put it back
        try {
            android.content.SharedPreferences dk = getSharedPreferences("ai_duck", MODE_PRIVATE);
            int sv = dk.getInt("saved", -1), dv = dk.getInt("ducked", -1);
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (sv > 0 && am.getStreamVolume(AudioManager.STREAM_MUSIC) <= Math.max(dv, 1)) am.setStreamVolume(AudioManager.STREAM_MUSIC, sv, 0);
            dk.edit().clear().apply();
        } catch (Throwable ignored) { }
        new Thread(() -> { if (!micAllowed(this) || !overlayAllowed(this)) fixPermissions(this); }).start();
        main.postDelayed(watchCheck, 6000);   // a moment after start, so Android can connect the watcher by itself first
        // the car waking up (screen on again, or the launcher started): start the wheel button watcher afresh
        try {
            android.content.IntentFilter f = new android.content.IntentFilter(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_USER_PRESENT);
            registerReceiver(wokeUp, f);
        } catch (Throwable ignored) { }
        main.postDelayed(this::showArm, 4000);
        try {
            android.content.IntentFilter gf = new android.content.IntentFilter(GhostActivity.ACTION_SLOT);
            registerReceiver(ghostRx, gf);
            sendBroadcast(new Intent(GhostActivity.ACTION_ASK).setPackage(getPackageName()));
        } catch (Throwable ignored) { }
        startWake();
    }

    /** Close the chat (double press on the wheel mic button). */
    static void closeNow(Context c) {
        try { c.startService(new Intent(c, AiChat.class).setAction("close")); } catch (Throwable ignored) { }
    }

    /** Open the chat now (wheel mic button, see KeyWatch / VoiceEntry). */
    static void startNow(Context c) {
        try { c.startService(new Intent(c, AiChat.class).setAction("chat")); } catch (Throwable ignored) { }
    }

    @Override public int onStartCommand(Intent i, int f, int id) {
        if (i != null && "chat".equals(i.getAction())) { main.post(this::hideArm); main.post(this::pressMic); }
        if (i != null && "close".equals(i.getAction())) main.post(this::endChat);
        return START_STICKY;
    }

    // ---------------- walkie-talkie (Air 2026-11-22): press = talk, press again = finished → answer at once ----------------
    private volatile boolean talking, activityOpen, heard, manual, autoEnd, pendingTalk;
    private volatile long lastVoiceAt;
    private static final int C_LISTEN = 0xFF3AA0FF, C_HEAR = 0xFF2EE59D, C_ANSWER = 0xFF7C4DFF, C_REPEAT = 0xFFFF8A1F;
    private final Runnable hideLater = () -> closeWhenQuiet();
    private volatile long lastSoundAt;   // the last moment the microphone heard a voice (talking turn or not)
    // (Air 2026-11-23: "I can't press to stop and it keeps waiting because of the noise while driving") road noise is
    // as loud as a voice, so a turn started by the wake word ends on WORDS: Gemini writes down what it hears, noise
    // gives no words. 1.8 s without new words = finished; no words at all within 6 s = only noise; 20 s at most.
    private volatile long lastWordsAt, openedAt;

    /** Never close while someone is still talking (Air 2026-11-22: "I'm still talking and it closes"). */
    private void closeWhenQuiet() {
        if (System.currentTimeMillis() - lastWordsAt < 3000) { main.postDelayed(this::closeWhenQuiet, 1000); return; }
        // (Air 2026-11-28) keep listening: never closes, just listens afresh; translate: waits for the next press
        if (listenMode()) { restartListen(); return; }
        if (translating()) { goIdle(); return; }
        if (!prefs.aiAutoClose()) { goIdle(); return; }   // (Air 2026-11-26) stays open: closed only by ✕, double press or "ปิดระบบ"
        endChat();
    }

    /** Open but not listening: waits for the name or the mic button. */
    private void goIdle() {
        if (!chatting) return;
        main.removeCallbacks(noAnswer);
        if (activityOpen) {
            activityOpen = false; dropReply = true;
            WebSocket s = ws;
            if (s != null && manual) s.send("{\"realtimeInput\":{\"activityEnd\":{}}}");
        }
        talking = false; wakeTurn = false;
        main.post(resumeMusic);
        duckOff();
        look(C_ANSWER, translating() ? pairText() + " · press the wheel mic, talk, press again"
                : "waiting · " + (WAKE_ON ? "say \"" + prefs.wakeWord() + "\" or " : "") + "press the mic · ✕ or \"ปิดระบบ\" closes");
    }
    private boolean silentStart;   // listening again after an answer: no beep
    private volatile boolean sayYesFirst;
    /** what to do once her "Yes" has been said */
    private volatile Runnable yesThen;
    /** (Air 2026-12-08: "not the car's voice") she says "Yes" herself, in her own voice, once connected; the listening
     *  starts when her "Yes" has left the speakers, so it isn't heard as your words */
    private void sayYes(Runnable then) {
        WebSocket s = ws;
        yesThen = then;
        // (Air 2026-12-08: "you said Yes after I finished") asking Google for the "Yes" takes a few seconds: her own
        // "Yes" is kept from the first time and played the moment she is connected
        byte[] kept = keptYes();
        if (kept != null) {
            yesRec = null;
            int step = 4800;
            for (int o = 0; o < kept.length; o += step) playQ.offer(java.util.Arrays.copyOfRange(kept, o, Math.min(kept.length, o + step)));
            main.postDelayed(this::waitYesVoice, 150);
            main.postDelayed(yesGiveUp, 4000);
            return;
        }
        yesRec = new java.io.ByteArrayOutputStream();
        try {
            if (s == null) throw new IllegalStateException();
            s.send(new JSONObject().put("clientContent", new JSONObject().put("turns", new JSONArray().put(new JSONObject()
                    .put("role", "user").put("parts", new JSONArray().put(new JSONObject().put("text",
                            "[The driver just called you. Answer with exactly one word: \"Yes\". Nothing else, no question.]")))))
                    .put("turnComplete", true)).toString());
        } catch (Throwable e) { yesThen = null; beep(); main.postDelayed(() -> { if (chatting) { silentStart = true; then.run(); } }, 200); return; }
        main.postDelayed(yesGiveUp, 5000);   // no answer from Google: a beep and listen anyway
    }
    /** her "Yes" being recorded the first time (null when not) */
    private volatile java.io.ByteArrayOutputStream yesRec;
    private java.io.File yesFile() { return new java.io.File(getFilesDir(), "yes_" + prefs.aiVoice().replaceAll("[^A-Za-z0-9]", "") + ".pcm"); }
    private byte[] keptYes() {
        try {
            java.io.File f = yesFile();
            if (!f.exists() || f.length() < 4000 || f.length() > 400_000) return null;
            byte[] b = new byte[(int) f.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) { int n = 0; while (n < b.length) { int k = in.read(b, n, b.length - n); if (k < 0) break; n += k; } }
            return b;
        } catch (Throwable e) { return null; }
    }
    private void keepYes() {
        java.io.ByteArrayOutputStream r = yesRec;
        yesRec = null;
        if (r == null) return;
        byte[] b = r.toByteArray();
        // only a short answer is kept (just "Yes"): a long one means she said more
        if (b.length < 4000 || b.length > OUT_RATE * 2 * 2) return;
        try (java.io.FileOutputStream o = new java.io.FileOutputStream(yesFile())) { o.write(b); } catch (Throwable ignored) { }
    }
    private final Runnable yesGiveUp = () -> { if (yesThen != null) { beep(); runYes(); } };
    private void waitYesVoice() {
        if (yesThen == null) return;
        if (playQ.isEmpty() && !speaking) main.postDelayed(this::runYes, 400);
        else main.postDelayed(this::waitYesVoice, 100);
    }
    private void runYes() {
        main.removeCallbacks(yesGiveUp);
        Runnable then = yesThen;
        yesThen = null;
        if (then != null && chatting) { silentStart = true; then.run(); }
    }

    private void pressMic() {
        wakeTurn = false;
        if (!chatting) { byPress = true; startChat(); return; }   // opens, and starts listening as soon as Gemini is connected
        if (talking) { pressedFinish = true; finishTalk(); pressedFinish = false; } else { byPress = true; startTalk(); }
    }
    /** this turn was started with the mic button: everything is sent, no voice check (Air 2026-11-22: it closed while talking) */
    private volatile boolean byPress;
    private volatile boolean wordsThisTurn, dropReply, pressedFinish;
    private volatile String lastAnswer = "";

    /** Gemini's own voice coming back through the microphone (Air 2026-11-22: "you: ok ค่ะ" five times): a lone
     *  short filler word, or words Gemini itself just said. Only for turns that ended by themselves, never a press. */
    private static boolean closesSystem(String t) {
        String e = t.replaceAll("[\\s.,!?…]+$", "");
        return e.matches("(?s).*ปิด\\s*ระบบ\\s*(นะ)?\\s*(ครับ|คับ|คะ|ค่ะ|ค๊ะ)?") || e.matches("(?s).*\\bclose\\s+(the\\s+)?system(\\s+please)?");
    }

    private static boolean endsSentence(String t) {
        String e = t.replaceAll("[\\s.,!?…]+$", "");
        if (t.trim().endsWith("?")) return true;
        if (e.endsWith("ครับ") || e.endsWith("คับ") || e.endsWith("คะ") || e.endsWith("ค่ะ") || e.endsWith("ค๊ะ") || e.endsWith("please")) return true;
        // (Air 2026-11-26) a question from the driver is finished too: Thai question words at the end
        String[] q = {"ไหม", "มั้ย", "มั๊ย", "หรือเปล่า", "รึเปล่า", "ป่าว", "ปะ", "หรือไม่", "หรือยัง", "อะไร", "อะไรบ้าง", "ที่ไหน", "ตรงไหน",
                "เท่าไหร่", "เท่าไร", "กี่โมง", "เมื่อไหร่", "ยังไง", "อย่างไร", "ทำไม", "ใคร", "บ้าง", "ได้ไหม"};
        for (String w : q) if (e.endsWith(w)) return true;
        return false;
    }

    /** she asked something ("close the sunshade?"): a short "yes" / "ครับ" is the answer, never an echo */
    private volatile boolean awaitingAnswer;
    private boolean isEcho() {
        if (awaitingAnswer) return false;   // (Air 2026-11-28: "yes" was dropped as an echo, the sunshade never closed)
        String y = you.toString().trim().toLowerCase(java.util.Locale.US).replaceAll("[\\s.,!?]+", " ").trim();
        if (y.isEmpty()) return true;
        String bare = y.replace(" ", "");
        String[] fillers = {"ok", "okay", "ค่ะ", "คะ", "ครับ", "นะคะ", "okค่ะ", "okayค่ะ", "โอเค", "โอเคค่ะ", "ใช่", "อืม", "yes", "yeah", "mm"};
        for (String f : fillers) if (bare.equals(f)) return true;
        String g = (lastAnswer + gem).toLowerCase(java.util.Locale.US).replace(" ", "");
        return bare.length() >= 2 && g.contains(bare);
    }

    private void startTalk() {
        main.removeCallbacks(hideLater);
        main.removeCallbacks(noAnswer);
        if (!ready) { pendingTalk = true; return; }
        // (Air 2026-12-08: "the first word gets missed when I talk before she's connected") the first turn of a chat
        // starts with her saying "Yes": that means she is connected and listening from then on
        // ("Yes" when ready was tried on 2026-12-08 and taken out again at Air's request: it came at the wrong time)
        playQ.clear();                     // talking over Gemini stops its answer
        heard = false; activityOpen = false; lastVoiceAt = 0;
        talking = true;
        look(C_LISTEN, "listening… speak now");
        if (!speaking) { final CarControl cc = control; musicOn = musicAtStart || cc == null || cc.musicPlaying(); }
        if (!speaking) duckTo(16); else duckOn();   // (2026-12-06) 16 dB while you talk (24 took the volume bar too low)   // (Air 2026-11-27) music down only while you talk and she answers
        if (!silentStart) beep();
        silentStart = false;
        // (Air 2026-11-25: stuck on "listening… speak now" for ever) every turn has a way out: no words for a while = it closes
        main.postDelayed(noAnswer, byPress ? 30_000 : 12_000);
    }
    /** this turn was started by the wake word: everything heard is sent (road noise can hide a voice from the level
     *  check), and it ends on words, see the mic thread */
    private volatile boolean wakeTurn;

    /** Finished talking: Gemini answers straight away. Nothing heard: say so, nothing is sent. */
    private final Runnable resumeMusic = this::resumeMusicNow;
    private void resumeMusicNow() { final CarControl cc = control; if (!talking && cc != null) musicQ.execute(cc::resumeAfterListening); }

    private void finishTalk() {
        if (!talking) return;
        if (!modeHandled && modeWords(you.toString()) != null) { applyModeWords(you.toString().toLowerCase(java.util.Locale.US)); return; }
        talking = false;
        main.postDelayed(resumeMusic, 400);
        autoEnd = false;
        if (activityOpen) {
            activityOpen = false;
            WebSocket s = ws;
            if (s != null && manual) s.send("{\"realtimeInput\":{\"activityEnd\":{}}}");
            if ((!wordsThisTurn || isEcho()) && !pressedFinish) {
                // only noise (no words came back): whatever Gemini says to it is dropped, and it keeps waiting quietly
                dropReply = true;
                talking = true; heard = false;
                look(C_LISTEN, "listening… (closes in 10 s if you say nothing)");
                main.removeCallbacks(noAnswer);
                main.postDelayed(noAnswer, 10_000);
                return;
            }
            look(C_ANSWER, "answering…");
        } else {
            look(C_REPEAT, "didn't hear you: say it again (or press the mic)");
            talking = true;                         // keep listening
            main.removeCallbacks(noAnswer);
            main.postDelayed(noAnswer, 10_000);
        }
    }


    /** After an answer (Air 2026-11-22): it listens again by itself, so a conversation needs no presses to start;
     *  press the mic when you've finished, or a 2 s pause finishes it. Nothing said within 10 s: it closes. */
    private void answerDone() {
        if (talking || !chatting) return;
        main.postDelayed(this::listenAgain, 1500);   // after Gemini's voice has really left the speakers (it heard itself at 0.8 s)
    }

    /** her answer is still coming from Google (a pause in her voice is not the end): set by audio, cleared by turnComplete */
    private volatile boolean modelTurnOpen;
    private void listenAgain() {
        if (talking || !chatting || speaking || !playQ.isEmpty()) return;
        if (modelTurnOpen) return;   // (2026-12-02) a gap in her voice brought the music back up mid-answer; turnComplete calls again
        if (translating()) { duckOff(); look(C_ANSWER, pairText() + " · press the wheel mic, talk, press again"); return; }   // walkie-talkie only
        if (picking && !askedQuestion()) { duckOff(); look(C_ANSWER, "tap 2 languages, or press the mic and say them"); return; }
        if (listenMode()) { listenTurn(); return; }
        // (Air 2026-11-22: "ค่ะ ค่ะ ค่ะ" — its own voice came back through the microphone) after a plain answer it only
        // listens again when Settings says so; after a question it does (to hear the answer)
        if (!askedQuestion()) {   // the old "keep listening after every answer" is gone for good (Air 2026-11-22)
            duckOff();   // (Air 2026-11-27) she has finished: music back to normal until the name is said again
            look(C_ANSWER, prefs.aiAutoClose() ? "done · press the mic to talk again · closes in 10 s"
                    : "done · " + (WAKE_ON ? "say \"" + prefs.wakeWord() + "\" or " : "") + "press the mic · ✕ or \"ปิดระบบ\" closes");
            main.removeCallbacks(hideLater);
            main.postDelayed(hideLater, 10_000);
            return;
        }
        silentStart = true;
        awaitingAnswer = true;
        byPress = false;
        // (Air 2026-11-25: "if you ask me to confirm, listen at once, no wake word") like a wake-word turn: everything
        // heard is sent (road noise can't hide the answer) and it ends on words
        autoEnd = true; wakeTurn = true;
        startTalk();
        look(C_LISTEN, askedQuestion() ? "listening for your answer…" : "listening… (closes in 10 s if you say nothing)");
        main.removeCallbacks(noAnswer);
        main.postDelayed(noAnswer, askedQuestion() ? 20_000 : 10_000);
    }

    // closes when no words came for a while, even if road noise keeps the microphone busy
    private final Runnable noAnswer = () -> { if (talking && (!activityOpen || System.currentTimeMillis() - lastWordsAt > 8000)) closeWhenQuiet(); };

    /** Gemini asked something ("Open the sunroof?"): it waits 20 s for the answer instead of 10. */
    private boolean askedQuestion() {
        // (Air 2026-11-28: "after asking for confirmation she doesn't listen and closes herself") music or her own voice
        // coming back through the microphone after her turn started a new turn and wiped what she said: the question
        // is also looked for in her last finished answer
        return asked(gem.toString()) || ((newTurn || gem.length() == 0) && asked(lastAnswer));
    }
    private static boolean asked(String said) {
        if (said == null) return false;
        // (Air 2026-11-25) her questions end with ครับ as well as คะ: take the polite ending off, then look for the question
        String g = said.trim().toLowerCase(java.util.Locale.US).replaceAll("[\\s.!…]+$", "");
        if (g.isEmpty()) return false;
        if (g.endsWith("?")) return true;
        String tail = g.length() > 80 ? g.substring(g.length() - 80) : g;
        if (tail.contains("?") || tail.contains("confirm") || tail.contains("ยืนยัน") || tail.contains("แน่ใจ")
                || tail.contains("do you want") || tail.contains("should i") || tail.contains("would you like")) return true;
        g = g.replaceAll("\\s*(ครับผม|ครับ|คับ|ค่ะ|คะ|ค๊ะ|นะ|จ๊ะ|จ้ะ)\\s*$", "").replaceAll("\\s*(ครับ|คะ|ค่ะ|นะ)\\s*$", "").trim();
        String[] q = {"ไหม", "มั้ย", "หรือเปล่า", "หรือไม่", "ใช่ไหม", "รึเปล่า", "อะไร", "ไหน", "เท่าไหร่", "เมื่อไหร่", "ยังไง", "อย่างไร", "หรือยัง", "ดีไหม"};
        for (String w : q) if (g.endsWith(w)) return true;
        return false;
    }

    /** The wheel button watcher: switched on again whenever an update turned it off (checked every minute). */
    private final android.content.BroadcastReceiver wokeUp = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { main.postDelayed(AiChat.this::showArm, 1500); }
    };
    // (Air 2026-11-23) after a car start the wheel mic goes to BYD again: a small button to tap once, "like Snow
    // Assistant, which has to be opened first"; it switches the mic button to the chat and disappears
    private View arm;
    private void showArm() {
        if (arm != null || !alive || !prefs.aiChat()) return;
        boolean after = KeyWatch.store(this).getBoolean("restartedForWatcher", false);
        android.widget.TextView t = new android.widget.TextView(this);
        t.setText("\uD83C\uDFA4  Tap: wheel mic \u2192 " + prefs.aiName());
        t.setTextSize(16); t.setTextColor(0xFFFFFFFF); t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setPadding(Ui.dp(this, 18), Ui.dp(this, 10), Ui.dp(this, 18), Ui.dp(this, 10));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xE61E88E5); bg.setCornerRadius(Ui.dp(this, 22));
        t.setBackground(bg);
        t.setOnClickListener(v -> {
            t.setText("\uD83C\uDFA4  switching\u2026");
            new Thread(() -> {
                final boolean ok = KeyWatch.restart(AiChat.this);
                KeyWatch.keepOff(AiChat.this);
                main.post(() -> {
                    boolean re = KeyWatch.store(AiChat.this).getString("lastFix", "").contains("reinstalling");
                    t.setText(ok ? "\uD83C\uDFA4  wheel mic \u2192 " + prefs.aiName() + " \u2713"
                            : re ? "\uD83C\uDFA4  re-installing the launcher \u00b7 back in about a minute" : "\uD83C\uDFA4  couldn't switch \u00b7 tap again");
                    if (ok) main.postDelayed(AiChat.this::hideArm, 1500);
                });
            }).start();
        });
        try {
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            @SuppressWarnings("deprecation") int type = WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL; lp.y = Ui.dp(this, 70);
            wm.addView(t, lp);
            arm = t;
            if (after) {   // back after the blue button reinstalled the launcher: say whether it worked
                KeyWatch.store(this).edit().putBoolean("restartedForWatcher", false).apply();
                t.setText("\uD83C\uDFA4  checking the wheel mic\u2026");
                main.postDelayed(() -> {
                    if (arm != t) return;
                    boolean ok = KeyWatch.running();
                    t.setText(ok ? "\uD83C\uDFA4  wheel mic \u2192 " + prefs.aiName() + " \u2713" : "\uD83C\uDFA4  still not working \u00b7 send Claude the test photo");
                    main.postDelayed(this::hideArm, ok ? 4000 : 15000);
                }, 6000);
            }
        } catch (Throwable ignored) { }
    }
    private void hideArm() {
        if (arm == null) return;
        try { ((WindowManager) getSystemService(WINDOW_SERVICE)).removeView(arm); } catch (Throwable ignored) { }
        arm = null;
    }

    private final Runnable watchCheck = new Runnable() {
        @Override public void run() {
            if (!alive) return;
            // not listed, or listed but not running (after a car start): repair it; checked every 20 s
            final boolean fix = !KeyWatch.isOn(AiChat.this);   // only when it is missing from Android's list; never a restart
            new Thread(() -> { if (fix) KeyWatch.ensureOn(AiChat.this); KeyWatch.keepOff(AiChat.this); }).start();
            main.postDelayed(this, 20_000);
        }
    };

    @Override public void onDestroy() {
        alive = false;
        try { unregisterReceiver(wokeUp); } catch (Throwable ignored) { }
        hideArm();
        wakeState = "off"; micLevel = -1;
        try { unregisterReceiver(ghostRx); } catch (Throwable ignored) { }
        endChat();
        if (wakeThread != null) wakeThread.interrupt();
        super.onDestroy();
    }

    // ---------------- wake word ----------------
    private void startWake() {
        wakeState = "loading the wake word engine (first time ~30 s)";
        wakeThread = new Thread(() -> {
            try {
                if (model == null) {
                    org.vosk.LibVosk.setLogLevel(org.vosk.LogLevel.WARNINGS);
                    model = new org.vosk.Model(org.vosk.android.StorageService.sync(this, "vosk-model", "model"));
                }
            } catch (Throwable e) { wakeState = "engine couldn't start: " + e.getClass().getSimpleName() + " " + e.getMessage(); status("Harley Quinn: wake word engine couldn't start (" + e.getClass().getSimpleName() + ")"); return; }
            wakeState = "ready";
            // only these phrases are listened for ("natee" isn't an English word: the nearest sounds stand in for it)
            // wake word = the assistant's two-word name from Settings (Air 2026-11-23, default "Harley Quinn"; "queen" for "Quinn")
            final String w1 = prefs.aiName1(), w2 = prefs.aiName2();
            String alt = w2.equals("quinn") ? ", \"" + w1 + " queen\"" : "";
            // (Air 2026-11-26) the wake word may also be ONE word ("susan"): then w2 is empty
            String ww = w2.isEmpty() ? w1 : w1 + " " + w2;
            // (Air 2026-11-28: "named her Alicia, 'Ali' opens it") the listener must pick from a list, so near-sounds were
            // squeezed into the name: common short words and parts of the name are in the list too, so "ali" stays "ali"
            StringBuilder decoys = new StringBuilder();
            java.util.Set<String> dd = new java.util.LinkedHashSet<>(java.util.Arrays.asList("ali", "alley", "ally", "alice", "allison", "lisa", "ella", "really", "okay", "hello", "music", "please"));
            // (Air 2026-11-28: then too hard to wake) a short list only, and only the first part of the name ("ali"), not every piece
            for (String w : new String[]{w1, w2}) if (w.length() >= 5) dd.add(w.substring(0, 3));
            dd.remove(w1); dd.remove(w2);
            for (String w : dd) decoys.append(", \"").append(w).append("\"");
            String grammar = "[\"" + ww + "\", \"hey " + ww + "\", \"hi " + ww + "\"" + alt + decoys + ", \"[unk]\"]";
            wakeWords = new String[]{w1, w2};
            wakeGrammar = grammar;
            WAKE_CONF = prefs.wakeConf() / 100.0 - 0.0005;   // 100 % = the listener's full certainty
            WAKE_ON = prefs.wakeOn();
            while (alive) {
                if (chatting) { sleep(300); continue; }
                // (Air 2026-12-09) wake word switched off: the microphone is let go, only the wheel mic button wakes her
                if (!WAKE_ON) { wakeState = "off (Settings: wake word off · wheel mic button only)"; micLevel = -1; sleep(500); continue; }
                Mic mic = null;
                try (org.vosk.Recognizer r = new org.vosk.Recognizer(model, IN_RATE, grammar)) {
                    r.setWords(true);   // per-word confidence, see isWake
                    if (!micAllowed(this)) { wakeState = "no microphone permission: Settings → AI chat → Fix permissions"; sleep(10_000); continue; }
                    mic = Mic.open(false);
                    if (mic == null) { wakeState = "microphone busy or refused (" + Mic.lastError + ")"; sleep(10_000); continue; }   // try again later
                    wakeState = "listening · " + mic.desc;
                    short[] b = new short[1600];   // 0.1 s at 16 kHz
                    while (alive && !chatting && WAKE_ON) {
                        int n = mic.read16k(b);
                        if (n <= 0) { sleep(50); continue; }
                        long sum = 0; for (int k = 0; k < n; k++) sum += Math.abs(b[k]);
                        micLevel = (int) Math.min(100, sum / n * 100 / 3000);   // 0 = silence; talking normally ≈ 20–80
                        boolean fin = r.acceptWaveForm(b, n);
                        String txt = fin ? r.getResult() : r.getPartialResult();
                        if (fin) { String h = heard(txt); if (!h.isEmpty()) lastHeard = h; }
                        if (fin && isWake(txt)) { r.reset(); main.post(() -> { autoEnd = true; byPress = false; wakeTurn = true; if (chatting) startTalk(); else startChat(); }); break; }
                    }
                } catch (Throwable e) {
                    wakeState = "error: " + e.getClass().getSimpleName();
                    sleep(5000);
                } finally {
                    if (mic != null) mic.close();
                }
            }
        }, "hey-natee");
        wakeThread.start();
    }

    /** For Settings → AI chat → Wake word check (2026-11-22: "Hey Natee chat, nothing happens"). */
    static volatile String wakeState = "not started (AI chat off?)", lastHeard = "";
    private volatile String wakeGrammar;
    static volatile int micLevel = -1;

    static boolean micAllowed(Context c) {
        return c.checkCallingOrSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
                && appOpAllowed(c, "android:record_audio");
    }

    static boolean overlayAllowed(Context c) {
        try { return android.provider.Settings.canDrawOverlays(c); } catch (Throwable e) { return true; }
    }

    private static boolean appOpAllowed(Context c, String op) {
        try {
            android.app.AppOpsManager ao = (android.app.AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
            return ao.checkOpNoThrow(op, android.os.Process.myUid(), c.getPackageName()) == android.app.AppOpsManager.MODE_ALLOWED;
        } catch (Throwable e) { return true; }
    }

    /** Gives NATEE the microphone and the floating windows through the car's own ADB. Returns what happened. */
    static String fixPermissions(Context c) {
        String p = c.getPackageName();
        try {
            Updater.adbShell(c, "pm grant " + p + " android.permission.RECORD_AUDIO; appops set " + p + " RECORD_AUDIO allow; appops set " + p + " SYSTEM_ALERT_WINDOW allow; pm grant " + p + " android.permission.WRITE_SECURE_SETTINGS");
        } catch (Exception e) { return "adb: " + e.getClass().getSimpleName(); }
        return "";
    }

    private static String heard(String json) {
        try { return new JSONObject(json).optString("text", "").trim(); } catch (Exception e) { return ""; }
    }

    private static volatile String[] wakeWords = {"harley", "quinn"};

    /** (Air 2026-11-25: "it opens when I didn't say it") only a FINISHED phrase counts (not a half-heard one), and the
     *  listener must be sure of both words: with only a few phrases to choose from, it used to squeeze any noise or
     *  talk into the name. WAKE_CONF is how sure (0..1). */
    /** how sure the listener must be, from Settings (Air 2026-11-26: 85 → 95 → 100 %) */
    static volatile double WAKE_CONF = 0.85;
    /** listening for the wake word at all (Settings → Voice assistant → Wake word on / off) */
    static volatile boolean WAKE_ON = true;
    private static boolean isWake(String json) {
        if (json == null) return false;
        try {
            org.json.JSONArray w = new org.json.JSONObject(json).optJSONArray("result");
            if (w != null) {
                String a = wakeWords[0], b = wakeWords[1];
                if (b.isEmpty()) {   // one-word wake word
                    for (int i = 0; i < w.length(); i++) {
                        org.json.JSONObject x = w.getJSONObject(i);
                        if (x.optString("word").equals(a) && x.optDouble("conf", 0) >= WAKE_CONF) return true;
                    }
                    return false;
                }
                for (int i = 0; i + 1 < w.length(); i++) {
                    org.json.JSONObject x = w.getJSONObject(i), y = w.getJSONObject(i + 1);
                    String wx = x.optString("word"), wy = y.optString("word");
                    boolean names = wx.equals(a) && (wy.equals(b) || (b.equals("quinn") && wy.equals("queen")));
                    if (names && x.optDouble("conf", 0) >= WAKE_CONF && y.optDouble("conf", 0) >= WAKE_CONF) return true;
                }
                return false;
            }
        } catch (Throwable ignored) { }
        String t = " " + json.toLowerCase(java.util.Locale.US).replaceAll("[^a-z]+", " ") + " ";
        String a = wakeWords[0], b = wakeWords[1];
        if (b.isEmpty()) return t.contains(" " + a + " ");
        // both words, one right after the other
        return t.contains(" " + a + " " + b + " ") || (b.equals("quinn") && t.contains(" " + a + " queen "));
    }

    // ---------------- chat ----------------
    private WebSocket ws;
    private OkHttpClient http;
    private AudioTrack track;
    private Thread micThread, playThread;
    private final LinkedBlockingQueue<byte[]> playQ = new LinkedBlockingQueue<>();
    private int modelIdx;
    private volatile boolean ready;
    private volatile long lastActive;
    private final StringBuilder you = new StringBuilder(), gem = new StringBuilder();
    private boolean newTurn = true;
    private AudioManager.OnAudioFocusChangeListener focus = f -> { };

    // ---- (Air 2026-12-08: "record and send after I call her") the microphone starts the moment she is called; what is
    // said while she is still connecting is kept and sent first, so the first words are never lost
    private volatile java.util.ArrayDeque<String> earlyAudio;
    private volatile boolean earlyVoiced;
    private volatile Mic earlyMic;
    private volatile Thread earlyThread;
    private void startEarlyMic() {
        earlyAudio = null; earlyVoiced = false;
        final java.util.ArrayDeque<String> buf = new java.util.ArrayDeque<>();
        earlyThread = new Thread(() -> {
            Mic m = null;
            for (int i = 0; i < 10 && m == null && chatting && !ready; i++) { m = Mic.open(true); if (m == null) sleep(100); }
            if (m == null) return;
            short[] b = new short[1600];
            int voiced = 0; boolean any = false;
            while (chatting && !ready && buf.size() < 200) {   // up to 20 s
                int n = m.read16k(b);
                if (n <= 0) continue;
                long sum = 0; for (int k = 0; k < n; k++) sum += Math.abs(b[k]);
                int lv = (int) Math.min(100, sum / n * 100 / 3000);
                voiced = lv > 12 ? voiced + 1 : 0;
                if (voiced >= 3) any = true;
                byte[] out = new byte[n * 2];
                for (int k = 0; k < n; k++) { out[2 * k] = (byte) b[k]; out[2 * k + 1] = (byte) (b[k] >> 8); }
                buf.addLast("{\"realtimeInput\":{\"audio\":{\"mimeType\":\"audio/pcm;rate=16000\",\"data\":\""
                        + Base64.encodeToString(out, Base64.NO_WRAP) + "\"}}}");
            }
            earlyVoiced = any;
            earlyAudio = buf;
            if (chatting) earlyMic = m; else m.close();   // the chat's own microphone carries on with it
        }, "natee-early-mic");
        earlyThread.start();
    }
    /** the microphone that was already recording while connecting (null if none) */
    private Mic takeEarlyMic() {
        Thread t = earlyThread;
        if (t != null) try { t.join(1500); } catch (InterruptedException ignored) { }
        earlyThread = null;
        Mic m = earlyMic;
        earlyMic = null;
        return m;
    }

    private void startChat() {
        if (chatting || !alive) return;
        String key = prefs.aiKey();
        if (key.isEmpty()) { status("Natee chat: add your Gemini API key in Settings → AI chat"); return; }
        chatting = true; ready = false; retries = 0; picking = false;
        // music playing when the chat opens (before her own sound starts, so Android's "music active" means real music)
        // (Air 2026-12-06: "the volume bar goes down even with no music") Engine Sound and the launcher's own sounds made
        // Android's "music active" true: only a music app that is really playing counts now
        try { musicAtStart = control != null && control.musicPlaying(); } catch (Throwable e) { musicAtStart = false; }
        musicOn = musicAtStart;
        talking = false; activityOpen = false; pendingTalk = true;
        duckOn();
        lastActive = System.currentTimeMillis();
        you.setLength(0); gem.setLength(0); newTurn = true; lastAction = "";
        askPair = false; pickFirst = null;
        showBubble();
        // translate remembered but no languages yet: she asks for them first
        if ("translate".equals(prefs.aiMode()) && pair() == null) { picking = true; askPair = true; pendingTalk = false; refreshModes(); showPicker(true); }
        setState("connecting…");
        beep();
        startEarlyMic();
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        try { am.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK); } catch (Throwable ignored) { }
        modelIdx = 0;
        http = new OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(20, TimeUnit.SECONDS).build();
        connect();
    }

    private final Runnable quietCheck = new Runnable() {
        @Override public void run() {
            if (!chatting) return;
            // (Air 2026-11-22) no closing on quiet: it keeps listening until closed by the driver
            main.postDelayed(this, 1000);
        }
    };

    private void connect() {
        String url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=" + prefs.aiKey();
        final int idx = modelIdx;
        ws = http.newWebSocket(new Request.Builder().url(url).build(), new WebSocketListener() {
            // each model is tried first with the quick end-of-speech setting, then without it (in case Google refuses it)
            // each model is tried first in walkie-talkie mode (the app says when you start and stop), then without it
            @Override public void onOpen(WebSocket s, Response r) { manual = idx % 2 == 0; s.send(setupJson(models()[idx / 2], manual)); }
            @Override public void onMessage(WebSocket s, String text) { handle(text); }
            @Override public void onMessage(WebSocket s, ByteString bytes) { handle(bytes.utf8()); }
            @Override public void onClosed(WebSocket s, int code, String reason) { closed(idx, code, reason); }
            @Override public void onFailure(WebSocket s, Throwable t, Response r) {
                closed(idx, r != null ? r.code() : -1, t.getClass().getSimpleName() + (t.getMessage() != null ? ": " + t.getMessage() : ""));
            }
        });
    }

    private void closed(int idx, int code, String reason) {
        main.post(() -> {
            if (!chatting) return;
            if (!ready && idx == modelIdx && modelIdx + 1 < models().length * 2 && code != 1006 && code != -1) {   // this model refused: try the next
                modelIdx++;
                connect();
                return;
            }
            // Gemini ends a voice session after some minutes, or the network drops: connect again and keep listening
            if (idx == modelIdx && retries < 3) {
                retries++;
                ready = false;
                setState("reconnecting…");
                main.postDelayed(() -> { if (chatting) connect(); }, 1500);
                return;
            }
            setState("couldn't reach Gemini (" + code + (reason == null || reason.isEmpty() ? "" : " " + reason) + ")");
            main.postDelayed(this::endChat, 6000);
        });
    }

    /** Google Search for current things: weather, news, places, prices (Air 2026-11-22: "she should answer everything").
     *  Only on the first try of each model; if Google refuses it, the next try works without it. */
    private static JSONArray withSearch(JSONArray tools) throws Exception {
        return tools.put(new JSONObject().put("googleSearch", new JSONObject()));
    }

    /** Adds "close_chat": when the driver asks to close / stop / end the chat in any words, Gemini closes it. */
    private static JSONArray withClose(JSONArray tools) throws Exception {
        tools.getJSONObject(0).getJSONArray("functionDeclarations").put(new JSONObject().put("name", "set_assistant")
                .put("description", "Change your own voice (woman/man: female calm, female bright, male deep, male lively), your name (any language), or the wake word (one or two English words). Pass only what the driver asked to change.")
                .put("parameters", new JSONObject().put("type", "object").put("properties", new JSONObject()
                        .put("voice", new JSONObject().put("type", "string").put("description", "female calm, female bright, male deep or male lively"))
                        .put("name", new JSONObject().put("type", "string").put("description", "your new name, any language"))
                        .put("wake_word", new JSONObject().put("type", "string").put("description", "one or two English words the driver says to call you")))));
        tools.getJSONObject(0).getJSONArray("functionDeclarations").put(new JSONObject().put("name", "set_ai_mode")
                .put("description", "Switch this chat's mode: normal (as usual), keep_listening (the box stays open and you always listen and answer, until the driver says close or double presses), or translate (you only translate between two languages, walkie-talkie). For translate you need both languages: if the driver didn't name them, ask which two first, then call this with both.")
                .put("parameters", new JSONObject().put("type", "object").put("properties", new JSONObject()
                        .put("mode", new JSONObject().put("type", "string").put("description", "normal, keep_listening or translate"))
                        .put("language1", new JSONObject().put("type", "string").put("description", "translate: first language in English, e.g. English"))
                        .put("language2", new JSONObject().put("type", "string").put("description", "translate: second language in English, e.g. Thai")))
                        .put("required", new JSONArray().put("mode"))));
        tools.getJSONObject(0).getJSONArray("functionDeclarations").put(new JSONObject().put("name", "chat_box_side")
                .put("description", "Move this chat box to the left or right window on the screen (e.g. 'move chat box left', 'ย้ายแชทไปขวา').")
                .put("parameters", new JSONObject().put("type", "object").put("properties", new JSONObject()
                        .put("side", new JSONObject().put("type", "string").put("description", "left or right")))
                        .put("required", new JSONArray().put("side"))));
        tools.getJSONObject(0).getJSONArray("functionDeclarations").put(new JSONObject().put("name", "close_chat")
                .put("description", "Close this chat when the driver asks to close, stop or end it (e.g. 'close Natee chat', 'ปิดแชท'). Say a short goodbye first."));
        return tools;
    }

    // ---- memory (Air 2026-11-26: "remember everything we talk about"): today's conversation is kept on the head unit
    // and given to Gemini again whenever it connects (it ends a voice session after some minutes, or the chat closes)
    private void remember(String said, String answer) {
        if ("translate".equals(sessionKind)) return;   // translations aren't conversations with her
        said = said.trim(); answer = answer.trim();
        if (said.isEmpty() && answer.isEmpty()) return;
        android.content.SharedPreferences m = getSharedPreferences("ai_memory", MODE_PRIVATE);
        String today = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date());
        String log = keptLog(m.getString("log2", "")) + "[" + today + "] Driver: " + cut(said) + "\n[" + today + "] You: " + cut(answer) + "\n";
        String[] lines = log.split("\n");
        if (lines.length > 300) log = android.text.TextUtils.join("\n", java.util.Arrays.copyOfRange(lines, lines.length - 300, lines.length)) + "\n";
        m.edit().putString("log2", log).apply();
    }
    /** (Air 2026-11-28) what is kept: the last 1 / 3 / 7 / 30 days (Settings), at most the last 150 exchanges */
    private String keptLog(String log) {
        if (log.isEmpty()) return "";
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.add(java.util.Calendar.DAY_OF_YEAR, -(prefs.aiMemoryDays() - 1));
        String from = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(cal.getTime());
        StringBuilder b = new StringBuilder();
        for (String l : log.split("\n")) if (l.length() > 12 && l.charAt(0) == '[' && l.substring(1, 11).compareTo(from) >= 0) b.append(l).append('\n');
        return b.toString();
    }
    private static String cut(String t) { t = t.replace('\n', ' '); return t.length() > 400 ? t.substring(0, 400) + "…" : t; }
    private String memory() {
        String log = keptLog(getSharedPreferences("ai_memory", MODE_PRIVATE).getString("log2", ""));
        String today = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date());
        return log.isEmpty() ? "" : " Today is " + today + ". Your earlier conversations with the driver, oldest first (remember them, continue naturally, don't repeat them):\n" + log;
    }

    private String setupJson(String model, boolean quickEnd) {
        sessionKind = wantKind();
        if ("translate".equals(sessionKind)) return translateSetup(model, quickEnd);
        try {
            String lang = prefs.aiLang();
            String li = "en".equals(lang) ? "Always answer in English." : "th".equals(lang) ? "Always answer in Thai." :
                    "LANGUAGE RULE (most important): answer in the language of the driver's LAST sentence only. If they just spoke Thai, answer only in Thai."
                    + " If they just spoke English, answer only in English, even if earlier talk or your memory was in Thai. Never mix the two in one answer.";
            JSONObject voice = new JSONObject().put("prebuiltVoiceConfig", new JSONObject().put("voiceName", prefs.aiVoice()));
            JSONObject gen = new JSONObject().put("responseModalities", new JSONArray().put("AUDIO"))
                    .put("speechConfig", new JSONObject().put("voiceConfig", voice));
            JSONObject sys = new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text",
                    "You are " + prefs.aiName() + " (the driver calls you by saying \"" + prefs.wakeWord() + "\"), a friendly voice assistant in the driver's BYD Atto 3 electric car in Thailand. The driver is"
                            + " driving: keep answers short and easy to listen to (one to three sentences), no lists or links."
                            + " You cannot see the road. You can read the car's information with get_car_info (use it whenever the"
                            + " driver asks about the car: range, battery, tyres, air, temperatures, trip, doors) and change comfort"
                            + " things only: fan, temperature, A/C on/off, A/C auto, front defrost, air direction, inside/outside air, air purifier, sunshade, sunroof. You can also open apps (open_app), start navigation in Google Maps (navigate, e.g. home) or in Ghost Race when the driver says so (navigate_ghost_race), open YouTube videos (youtube_video), control"
                            + " the music (music), change the launcher's own screen (range graph view: set_range_view; bottom graph averages, km shown and zoom: set_trip_graph; speed limit warning: set_speed_limit; Fastest X km tile and Best X km stretches: set_stretch_km; Auto Sport speed: set_auto_sport; screen brightness: set_screen_brightness; two apps side by side: split_screen; Engine Sound on/off: engine_sound; which engine sound: engine_sound_choose; Engine Sound gauge style: engine_gauge; engine / blow-off / turbo / shift loudness: engine_sound_level; colour theme: set_theme; swap the left and right windows: swap_sides; like the song playing: music action like; YouTube Music liked songs or library: youtube_music_list; Ghost Race big / small left / small right, favourites list, navigation / map mode, tolls, fastest / shortest: ghost_race), and save notes for the developer (report_problem) when the driver"
                            + " reports something not working or has an idea for a new function. Never anything about driving."
                            + " Understand casual requests (\"too hot\" = temperature down 1-2 degrees or fan up). After a change,"
                            + " say in a few words what you did (\"Fan 4.\"); if the result says it failed, say so plainly."
                            + " For anything current (weather, news, traffic, opening hours, prices, places, facts you aren't sure of) use Google"
                            + " Search; for \"here\" or \"near me\" use the car's location from get_car_info (lat, lng). Answer everything you can."
                            + " For EVERY change in the car (fan, temperature, A/C, sunroof, sunshade), apps, music or navigation you MUST call the"
                            + " tool again, every single time, even if you did the same thing a minute ago: never answer from memory."
                            + " Several changes in one sentence = several tool calls."
                            + " Never say something is done, playing or open before the tool's result comes back; then say only what the"
                            + " result says (if it says it didn't work, say that)."
                            + " Never refuse music, apps or videos yourself because the car might be moving: always call the tool, it knows the"
                            + " car's state and the driver's settings, and tells you if something can't open."
                            + " If what you hear is only noise, music, silence or no clear words, do not answer at all: stay silent."
                            + " Don't ask \"anything else?\" after every answer."
                            + " \"ปิดระบบ\", \"close system\" or \"close the system\" ALWAYS means close this chat (call close_chat), never the A/C or anything in the car. Never switch the A/C off."
                            + " Open, close or stop the SUNSHADE or the SUNROOF straight away when asked: never ask the driver to confirm first. The sunshade is the cloth under the glass; the sunroof is the glass itself: never mix them up."
                            + " This chat has modes the driver can switch by voice (set_ai_mode): normal, keep listening, translate. The chat box can be moved left or right (chat_box_side). \"Translator\", \"translation\", \"interpreter\" or \"แปลภาษา\" mode means set_ai_mode translate, never an app. Never say a mode is on unless set_ai_mode was just called and said so."
                            + ("listen".equals(sessionKind) ? " KEEP-LISTENING MODE IS ON: the microphone is always open. Answer only what is said to you; if people are talking to each other, on the phone, or it is radio or song lyrics, stay completely silent." : "")
                            + " " + li + memory())));
            JSONObject setup = new JSONObject().put("model", model).put("generationConfig", gen).put("systemInstruction", sys)
                    .put("inputAudioTranscription", new JSONObject()).put("outputAudioTranscription", new JSONObject())
                    .put("tools", quickEnd ? withSearch(withClose(CarControl.tools())) : withClose(CarControl.tools()));
            // walkie-talkie (Air 2026-11-22): Google doesn't guess when you've finished; the app tells it (second mic press)
            if (quickEnd) setup.put("realtimeInputConfig", new JSONObject().put("automaticActivityDetection", new JSONObject().put("disabled", true)));
            return new JSONObject().put("setup", setup).toString();
        } catch (Exception e) { return "{}"; }
    }

    private void handle(String text) {
        try {
            JSONObject m = new JSONObject(text);
            if (m.has("setupComplete")) { main.post(this::onReady); return; }
            if (m.has("goAway")) return;
            JSONObject tc = m.optJSONObject("toolCall");
            if (tc != null) { runTools(tc.optJSONArray("functionCalls")); return; }
            JSONObject sc = m.optJSONObject("serverContent");
            if (sc == null) return;
            JSONObject it = sc.optJSONObject("inputTranscription");
            if (it != null && it.optString("text").length() > 0) {
                final String t = it.optString("text");
                main.post(() -> {
                    if (newTurn) { you.setLength(0); gem.setLength(0); lastAction = ""; newTurn = false; modeHandled = false; }
                    you.append(t); lastActive = System.currentTimeMillis(); showText();
                    if (t.trim().length() > 0 && !t.trim().startsWith("<")) {
                        wordsThisTurn = true; lastWordsAt = System.currentTimeMillis();
                        // the words came in after the turn was taken for noise: it was you after all, let the answer through
                        if (dropReply && !activityOpen && talking && !isEcho()) { dropReply = false; talking = false; main.removeCallbacks(noAnswer); look(C_ANSWER, "answering…"); }
                    }   // "<noise>" isn't words
                    if (talking) look(C_HEAR, (byPress ? "I hear you · press the mic when you've finished" : "I hear you · pause when you've finished"));
                    String all = you.toString().toLowerCase(java.util.Locale.US);
                    // "close <any spelling of Natee> chat" / "ปิด…แชท" (the name is written differently each time)
                    boolean close = all.matches("(?s).*\\bclose\\b.{0,20}\\bchat\\b.*") || all.matches("(?s).*ปิด.{0,20}แชท.*")
                            || all.contains("bye natee") || all.contains("ปิดนที") || all.contains("ปิด นที");
                    // (Air 2026-11-28) keep listening ends with a plain "close" too
                    String bare = all.trim().replaceAll("[\\s.,!?]+", " ").trim();
                    if (listenMode() && (bare.equals("close") || bare.equals("ปิด") || bare.equals("close please") || bare.equals("ปิดเลย"))) close = true;
                    if (close) main.postDelayed(this::endChat, 1500);
                    // (Air 2026-11-29: "open translator mode" didn't switch) the mode words are caught here, not left to her
                    if (!modeHandled && modeWords(all) != null) {
                        final String said = all;
                        main.postDelayed(() -> { if (!modeHandled && said.equals(you.toString().toLowerCase(java.util.Locale.US))) applyModeWords(said); }, 1000);
                    }
                    // (Air 2026-11-24) "ปิดระบบ" / "close the system" closes it too, but only when it ends what was said
                    // ("ปิดระบบแอร์" is the A/C, not the chat): checked again a moment later
                    if (closesSystem(all)) main.postDelayed(() -> { if (closesSystem(you.toString().toLowerCase(java.util.Locale.US))) endChat(); }, 1200);
                    // (Air 2026-11-24) a sentence ending in ครับ / คับ / คะ / ค่ะ, or "please", is finished: answer at once
                    // (a short moment first, in case more words follow)
                    if (talking && activityOpen && endsSentence(all)) {
                        final long at = lastWordsAt;
                        main.postDelayed(() -> { if (talking && activityOpen && lastWordsAt == at && endsSentence(you.toString().toLowerCase(java.util.Locale.US))) finishTalk(); }, 700);
                    }
                });
            }
            JSONObject ot = sc.optJSONObject("outputTranscription");
            if (ot != null && ot.optString("text").length() > 0) {
                final String t = ot.optString("text");
                if (!dropReply) main.post(() -> { if (newTurn) { you.setLength(0); gem.setLength(0); newTurn = false; } gem.append(t); showText(); });
            }
            JSONObject mt = sc.optJSONObject("modelTurn");
            if (mt != null) {
                JSONArray parts = mt.optJSONArray("parts");
                for (int i = 0; parts != null && i < parts.length(); i++) {
                    JSONObject d = parts.getJSONObject(i).optJSONObject("inlineData");
                    if (d != null && d.optString("mimeType").startsWith("audio") && !dropReply) {
                        modelTurnOpen = true;
                        byte[] pcm = Base64.decode(d.getString("data"), Base64.DEFAULT);
                        java.io.ByteArrayOutputStream yr = yesRec;
                        if (yr != null && yesThen != null) yr.write(pcm, 0, pcm.length);
                        playQ.offer(pcm);
                    }
                }
            }
            if (sc.optBoolean("interrupted")) { playQ.clear(); modelTurnOpen = false; }
            if (sc.optBoolean("turnComplete")) modelTurnOpen = false;
            if (sc.optBoolean("turnComplete") && dropReply) { dropReply = false; return; }
            if (sc.optBoolean("turnComplete") && yesThen != null) { keepYes(); main.post(() -> { awaitingAnswer = false; gem.setLength(0); newTurn = true; waitYesVoice(); }); return; }
            if (sc.optBoolean("turnComplete")) main.post(() -> { awaitingAnswer = false; remember(you.toString(), gem.toString()); lastAnswer = gem.toString(); newTurn = true; lastActive = System.currentTimeMillis(); if (playQ.isEmpty() && !speaking) answerDone(); });
        } catch (Exception ignored) { }
    }

    /** Gemini asked to read or change something: run it (comfort only, see CarControl) and send the answer back. */
    private void runTools(JSONArray calls) {
        if (calls == null) return;
        try {
            JSONArray out = new JSONArray();
            for (int i = 0; i < calls.length(); i++) {
                JSONObject fc = calls.getJSONObject(i);
                String name = fc.optString("name");
                JSONObject args = fc.optJSONObject("args");
                control.chatSoFar = (you.length() > 0 ? "you: " + you.toString().trim() : "") + (lastAction.length() > 0 ? " · last: " + lastAction : "");
                JSONObject r;
                if (modeHandled && !"get_car_info".equals(name)) r = new JSONObject().put("ok", true).put("result", "the app already switched the mode itself: do nothing, say nothing");
                else if ("close_chat".equals(name)) { r = new JSONObject().put("ok", true).put("result", "closing"); main.postDelayed(this::endChat, 2500); }
                else if ("set_assistant".equals(name)) r = setAssistant(args == null ? new JSONObject() : args);
                else if ("set_ai_mode".equals(name)) r = setModeTool(args == null ? new JSONObject() : args);
                else if ("chat_box_side".equals(name)) {
                    String sd = args == null ? "" : args.optString("side", "").toLowerCase(java.util.Locale.US);
                    final boolean toLeft = sd.contains("left") || sd.contains("ซ้าย");
                    main.post(() -> moveTo(toLeft));
                    r = new JSONObject().put("ok", true).put("result", "chat box moved to the " + (toLeft ? "left" : "right"));
                }
                else r = control.run(name, args == null ? new JSONObject() : args);
                if (!"get_car_info".equals(name)) main.post(() -> { lastAction = name.replace('_', ' ') + ": " + r.optString("result"); showText(); });
                out.put(new JSONObject().put("id", fc.optString("id")).put("name", name).put("response", r));
            }
            lastActive = System.currentTimeMillis();
            WebSocket s = ws;
            if (s != null) s.send(new JSONObject().put("toolResponse", new JSONObject().put("functionResponses", out)).toString());
        } catch (Exception ignored) { }
    }
    private CarControl control;
    private String lastAction = "";

    /** (Air 2026-11-26) her voice (woman / man), her name, and the wake word, by voice. A new voice or name needs a fresh
     *  connection (today's talk is remembered); a new wake word restarts the listener, so the chat closes. */
    private JSONObject setAssistant(JSONObject a) throws Exception {
        StringBuilder done = new StringBuilder();
        boolean reconnect = false, restart = false;
        String v = a.optString("voice", "").toLowerCase(java.util.Locale.US);
        if (!v.isEmpty()) {
            String id = v.contains("deep") || v.contains("ทุ้ม") ? "Charon" : v.contains("lively") || v.contains("สดใส") && (v.contains("man") || v.contains("ชาย")) ? "Puck"
                    : v.contains("male") && !v.contains("female") || v.contains("man") && !v.contains("woman") || v.contains("ชาย") ? "Charon"
                    : v.contains("bright") || v.contains("สดใส") ? "Kore" : "Aoede";
            if (!id.equals(prefs.aiVoice())) { prefs.setAiVoice(id); reconnect = true; }
            done.append("voice ").append(id.equals("Aoede") ? "female, calm" : id.equals("Kore") ? "female, bright" : id.equals("Charon") ? "male, deep" : "male, lively").append(". ");
        }
        String n = a.optString("name", "").trim();
        if (!n.isEmpty()) { prefs.setAiDisplay(n); reconnect = true; done.append("name ").append(n).append(". "); }
        String w = a.optString("wake_word", "").trim().toLowerCase(java.util.Locale.US).replaceAll("[^a-z ]", " ").trim();
        if (!w.isEmpty()) {
            String[] ws2 = w.split("\\s+");
            if (ws2.length > 2 || ws2[0].length() < 2 || (ws2.length == 2 && ws2[1].length() < 2))
                return new JSONObject().put("ok", false).put("result", "the wake word must be one or two English words, e.g. Susan or James Bond");
            prefs.setAiName(ws2[0], ws2.length == 2 ? ws2[1] : ""); restart = true; done.append("wake word ").append(prefs.wakeWord()).append(" (the chat closes to learn it). ");
        }
        if (done.length() == 0) return new JSONObject().put("ok", false).put("result", "nothing to change");
        if (restart) main.postDelayed(() -> { endChat(); stopSelf(); sync(this); }, 5000);
        else if (reconnect) main.postDelayed(() -> { WebSocket s = ws; if (s != null && chatting) { retries = 0; s.close(1000, "new voice"); } }, 5000);
        return new JSONObject().put("ok", true).put("result", done.toString().trim() + (reconnect && !restart ? " The new voice / name starts in a few seconds." : ""));
    }

    private int retries;

    private void onReady() {
        if (!chatting) return;
        ready = true;
        dropReply = false; modelTurnOpen = false;   // a fresh connection: nothing old left to drop
        retries = 0;
        if (micThread != null && micThread.isAlive()) { setState("connected"); if (pendingTalk) { pendingTalk = false; startTalk(); } afterReady(); return; }   // reconnected
        setState("connected");
        lastActive = System.currentTimeMillis();
        // (Air 2026-11-28: her voice sounded hoarse / crackly) a bigger buffer, so a busy head unit never runs it dry
        int ob = Math.max(AudioTrack.getMinBufferSize(OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT) * 4, OUT_RATE * 2);
        // (Air 2026-11-26 crash log: the car's sound service had crashed, "play() called on uninitialized AudioTrack" took the
        // whole launcher down) a speaker that couldn't be opened is said on screen instead, never a crash
        try {
            track = new AudioTrack(AudioManager.STREAM_MUSIC, OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT, ob, AudioTrack.MODE_STREAM);
            ownVoiceStream = true;   // normal media volume, never boosted (the music is ducked instead)
            if (track.getState() != AudioTrack.STATE_INITIALIZED) throw new IllegalStateException("not initialized");
            track.play();
        } catch (Throwable e) {
            try { if (track != null) track.release(); } catch (Throwable ignored) { }
            track = null;
            setState("the car's sound system isn't answering: turn the car off and on");
            main.postDelayed(this::endChat, 6000);
            return;
        }
        playThread = new Thread(() -> {
            while (chatting) {
                try {
                    byte[] a = playQ.poll(200, TimeUnit.MILLISECONDS);
                    if (a == null) { if (speaking) { speaking = false; lastActive = System.currentTimeMillis(); main.post(this::answerDone); } continue; }
                    if (!speaking) { speaking = true; main.post(() -> { main.removeCallbacks(hideLater); if (!talking) look(C_ANSWER, "answering…"); duckTo(prefs.duckSpeakDb()); }); }   // (Air 2026-12-06: music still too loud) set in Settings, 14 dB to start
                    AudioTrack t = track;
                    if (t != null) { if (voiceGain > 1.01f) louder(a, voiceGain); t.write(a, 0, a.length); }   // (2026-11-28) the big boost made her voice crackle
                } catch (InterruptedException e) { return; } catch (Throwable ignored) { }
            }
        }, "natee-play");
        playThread.start();
        micThread = new Thread(() -> {
            Mic mic = null;
            try {
                mic = takeEarlyMic();
                if (mic == null) mic = Mic.open(true);
                if (mic == null) { main.post(() -> setState("microphone busy (" + Mic.lastError + ")")); return; }
                try { if (android.media.audiofx.AcousticEchoCanceler.isAvailable()) android.media.audiofx.AcousticEchoCanceler.create(mic.rec.getAudioSessionId()).setEnabled(true); } catch (Throwable ignored) { }
                short[] b = new short[1600];   // 0.1 s at 16 kHz
                java.util.ArrayDeque<String> pre = new java.util.ArrayDeque<>();   // the 0.3 s before your voice starts
                double floor = 4;                                                    // the car's own noise (fan, road)
                // (Air 2026-11-24) the chat holds the microphone, so the wake word is listened for here too: after an
                // answer, saying the name starts listening again without pressing the mic
                org.vosk.Recognizer wakeR = null;
                try { if (model != null && wakeGrammar != null) { wakeR = new org.vosk.Recognizer(model, IN_RATE, wakeGrammar); wakeR.setWords(true); } } catch (Throwable ignored) { }
                int voiced = 0;
                while (chatting) {
                    int n = mic.read16k(b);
                    if (n <= 0) continue;
                    long sum = 0; for (int k = 0; k < n; k++) sum += Math.abs(b[k]);
                    int lv = (int) Math.min(100, sum / n * 100 / 3000);
                    micLevel = lv;
                    if (!activityOpen) floor = floor * 0.97 + Math.min(lv, floor + 8) * 0.03;
                    boolean loud = lv > Math.max(8, floor * 2 + 6);
                    voiced = loud ? voiced + 1 : 0;
                    boolean voice = voiced >= 3;   // 0.3 s of clear voice, not a bump of road noise
                    byte[] out = new byte[n * 2];
                    for (int k = 0; k < n; k++) { out[2 * k] = (byte) b[k]; out[2 * k + 1] = (byte) (b[k] >> 8); }   // 16-bit little-endian
                    String msg = "{\"realtimeInput\":{\"audio\":{\"mimeType\":\"audio/pcm;rate=16000\",\"data\":\""
                            + Base64.encodeToString(out, Base64.NO_WRAP) + "\"}}}";
                    WebSocket s = ws;
                    boolean someVoice = lv > Math.max(5, floor * 1.6 + 4);   // loose: for "you've stopped talking"
                    if (someVoice && !speaking) lastSoundAt = System.currentTimeMillis();   // not Gemini's own voice
                    // also while waiting for a voice, and (Air 2026-11-25) while she is answering: the name stops her and she listens
                    if (wakeR != null && !activityOpen) {
                        try {
                            boolean fin = wakeR.acceptWaveForm(b, n);
                            if (fin && isWake(wakeR.getResult())) {
                                wakeR.reset();
                                main.post(() -> {
                                    if (!chatting || activityOpen) return;
                                    playQ.clear();
                                    AudioTrack t = track;   // stop her voice now, not after what's already in the speaker
                                    if (t != null) try { t.pause(); t.flush(); t.play(); } catch (Throwable ignored) { }
                                    autoEnd = true; byPress = false; wakeTurn = true; startTalk(); look(C_HEAR, "I hear you · pause when you've finished");
                                });
                            }
                        } catch (Throwable ignored) { }
                    }
                    // (Air 2026-12-08) what was said while she was still connecting goes first, then the live voice
                    java.util.ArrayDeque<String> early = earlyAudio;
                    if (early != null && talking && s != null && !activityOpen) {
                        earlyAudio = null;
                        if (earlyVoiced) {
                            wakeTurn = false; wordsThisTurn = false;
                            activityOpen = true; heard = true; openedAt = System.currentTimeMillis();
                            if (manual) s.send("{\"realtimeInput\":{\"activityStart\":{}}}");
                            for (String m : early) s.send(m);
                            s.send(msg);
                            lastVoiceAt = System.currentTimeMillis();
                            main.post(() -> { if (talking) look(C_HEAR, (byPress ? "I hear you · press the mic when you've finished" : "I hear you · pause when you've finished")); });
                            continue;
                        }
                    }
                    if (!talking || s == null) { pre.clear(); continue; }
                    if (!activityOpen) {
                        pre.addLast(msg);
                        if (pre.size() > 3) pre.removeFirst();
                        if (!voice && !byPress && !wakeTurn) continue;
                        wakeTurn = false;   // pressed: you said you're talking, everything is sent
                        wordsThisTurn = false;
                        // your voice: tell Gemini you started, with the moment just before
                        activityOpen = true; heard = true; openedAt = System.currentTimeMillis();
                        if (manual) s.send("{\"realtimeInput\":{\"activityStart\":{}}}");
                        while (!pre.isEmpty()) s.send(pre.removeFirst());
                        lastVoiceAt = voice || someVoice ? System.currentTimeMillis() : 0;
                        if (voice || someVoice) main.post(() -> { if (talking) look(C_HEAR, (byPress ? "I hear you · press the mic when you've finished" : "I hear you · pause when you've finished")); });
                        continue;
                    }
                    s.send(msg);
                    if (!byPress) {   // wake word / listening again: no press will come, so words decide
                        long now = System.currentTimeMillis();
                        if (wordsThisTurn ? now - lastWordsAt > (listenMode() ? 1000 : 1800) : now - openedAt > 6000) { main.post(this::finishTalk); continue; }
                        if (now - openedAt > 20_000) { main.post(this::finishTalk); continue; }
                    }
                    if (byPress ? someVoice : loud) {
                        if (lastVoiceAt == 0) main.post(() -> { if (talking) look(C_HEAR, (byPress ? "I hear you · press the mic when you've finished" : "I hear you · pause when you've finished")); });
                        lastVoiceAt = System.currentTimeMillis();
                    }
                    // 2 s quiet after your voice = finished (or press the mic); never before any voice was heard
                    else if (lastVoiceAt > 0 && System.currentTimeMillis() - lastVoiceAt > 2000 && !(byPress && translating())) main.post(this::finishTalk);   // translate: only the second press finishes
                }
                if (wakeR != null) try { wakeR.close(); } catch (Throwable ignored) { }
            } catch (Throwable ignored) {
            } finally { if (mic != null) mic.close(); }
        }, "natee-mic");
        micThread.start();
        if (pendingTalk) { pendingTalk = false; startTalk(); }
        afterReady();
    }

    // ---- music at half volume while the chat is open (Air 2026-11-26). Her voice shares the music volume, so it is
    // made louder by the same amount: the music is quieter, she is as loud as before.
    private int savedVol = -1, duckedVol = -1;
    private volatile float voiceGain = 1f;
    private volatile boolean ownVoiceStream;
    // (Air 2026-11-28: "keep her voice at its normal volume, only the music lower") the car's volume is left alone;
    // the launcher asks Android to "duck" the other apps (music, YouTube) while she listens and talks. Her voice plays at
    // the normal media volume, as before.
    private android.media.AudioFocusRequest duckReq;
    private void duckOn() { duckTo(speaking ? prefs.duckSpeakDb() : 16); }
    /** (Air 2026-11-28: "with music I have to shout") the music goes down a lot while she LISTENS (about 24 dB, so the
     *  microphone hears you, not the song), and back up to about 10 dB down while she SPEAKS, with her voice made louder by
     *  the same amount. Back to normal when she has finished. */
    /** (Air 2026-12-04: "her voice is far too low, even with no music") the volume is only turned down when music is
     *  really playing; with no music her voice plays at the normal volume. Checked when you start talking. */
    private volatile boolean musicOn = true, musicAtStart = true;
    /** (Air 2026-12-14: "AI voice volume is too low when I play music") her voice plays on the same car volume as the
     *  music, so turning that volume down to make the music quieter turned HER down too, and the boost back is mostly
     *  held back by the anti-crackle limiter. Now the music app is PAUSED while she listens and speaks (her voice stays
     *  at full normal loudness) and plays again when she has finished. Only what can't be paused (the song video
     *  window, an app without play / pause) is still turned down as before. One queue, so a pause never lands after
     *  the play that follows it. */
    private static final java.util.concurrent.ExecutorService musicQ = java.util.concurrent.Executors.newSingleThreadExecutor();
    private int duckGen;
    private void duckTo(float wantDb) {
        final CarControl cc = control;
        if (cc == null) { duckVolume(wantDb); return; }
        final int gen = duckGen;
        musicQ.execute(() -> {
            cc.pauseForListening();
            try { Thread.sleep(500); } catch (InterruptedException ignored) { }   // the music app takes a moment to pause
            if (cc.musicPlaying()) main.post(() -> { if (gen == duckGen) duckVolume(wantDb); });   // still playing: can't be paused
        });
    }
    private void duckVolume(float wantDb) {
        if (!musicOn && savedVol <= 0) return;
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            int cur = savedVol > 0 ? savedVol : am.getStreamVolume(AudioManager.STREAM_MUSIC);
            if (cur <= 2) return;
            int dev = android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
            try { android.media.AudioDeviceInfo[] outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS); if (outs.length > 0) dev = outs[0].getType(); } catch (Throwable ignored) { }
            int to = cur; float db = 0;
            try {
                float d0 = am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, cur, dev);
                for (int v = cur - 1; v >= 1; v--) {
                    float d = d0 - am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, v, dev);
                    if (Float.isNaN(d) || Float.isInfinite(d)) break;
                    to = v; db = d;
                    if (d >= wantDb) break;
                }
            } catch (Throwable ignored) { }
            if (db <= 0) { to = Math.max(1, Math.round(cur * (wantDb > 15 ? 0.4f : 0.7f))); db = wantDb > 15 ? 14 : 6; }   // the car can't say
            // (Air 2026-12-03: her voice sounds better on the phone) only a small boost (max ~1.6x): the big one made her
            // voice rough; the music goes further down instead
            voiceGain = (float) Math.min(3.2, Math.pow(10, db / 20));   // raised back by the same (gently limited): her loudness stays as it was
            if (am.getStreamVolume(AudioManager.STREAM_MUSIC) != to) am.setStreamVolume(AudioManager.STREAM_MUSIC, to, 0);
            if (savedVol <= 0) savedVol = cur;
            duckedVol = to;
            getSharedPreferences("ai_duck", MODE_PRIVATE).edit().putInt("saved", savedVol).putInt("ducked", to).commit();
        } catch (Throwable ignored) { }
    }
    private void duckOff() {
        duckGen++;
        final CarControl cc = control;
        if (cc != null) musicQ.execute(cc::resumeAfterListening);   // the music she paused plays again
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (duckReq != null) am.abandonAudioFocusRequest(duckReq);
            // (Air 2026-11-28: the music stayed quiet) back up whenever it is still at or below our lowered level
            if (savedVol > 0 && am.getStreamVolume(AudioManager.STREAM_MUSIC) <= Math.max(duckedVol, 1)) am.setStreamVolume(AudioManager.STREAM_MUSIC, savedVol, 0);
        } catch (Throwable ignored) { }
        duckReq = null; savedVol = -1; duckedVol = -1; voiceGain = 1f;
        getSharedPreferences("ai_duck", MODE_PRIVATE).edit().clear().apply();
    }
    /** 16-bit little-endian PCM made louder, gently limited so it never crackles */
    private float limEnv = 1f;   // smooth limiter gain (no hard clipping, no crackle)
    private void louder(byte[] a, float g) {
        for (int i = 0; i + 1 < a.length; i += 2) {
            int v = (short) ((a[i] & 0xFF) | (a[i + 1] << 8));
            float x = v / 32768f, want = Math.abs(x) * g > 0.9f ? 0.9f / Math.abs(x) : g;
            limEnv = want < limEnv ? want : limEnv + (g - limEnv) * 0.0004f;   // instant down, slow back up
            int o = Math.round(Math.max(-1f, Math.min(1f, x * Math.min(limEnv, g))) * 32767f);
            a[i] = (byte) o; a[i + 1] = (byte) (o >> 8);
        }
    }

    private void endChat() {
        earlyAudio = null;
        { Mic em = earlyMic; earlyMic = null; if (em != null) try { em.close(); } catch (Throwable ignored) { } }
        yesThen = null; main.removeCallbacks(yesGiveUp);
        if (!chatting) return;
        chatting = false; ready = false; speaking = false; talking = false; activityOpen = false; pendingTalk = false; autoEnd = false; awaitingAnswer = false; modelTurnOpen = false;
        duckOff();
        // (the music she paused plays again in duckOff above)
        main.removeCallbacks(hideLater);
        if (ws != null) { try { ws.close(1000, "bye"); } catch (Throwable ignored) { } ws = null; }
        playQ.clear();
        if (track != null) { try { track.stop(); } catch (Throwable ignored) { } track.release(); track = null; }
        micThread = null; playThread = null;
        try { ((AudioManager) getSystemService(AUDIO_SERVICE)).abandonAudioFocus(focus); } catch (Throwable ignored) { }
        hideBubble();
    }

    // ---------------- bubble over the screen ----------------
    private View bubble, levelBar;
    private float shownLevel;

    private final Runnable levelTick = new Runnable() {
        @Override public void run() {
            if (levelBar == null || bubble == null) return;
            float want = talking ? Math.min(1f, Math.max(0, micLevel) / 60f) : 0f;
            shownLevel += (want - shownLevel) * 0.5f;   // quick but not jumpy
            View parent = (View) levelBar.getParent();
            int w = parent == null ? 0 : (int) (parent.getWidth() * shownLevel);
            android.view.ViewGroup.LayoutParams lp = levelBar.getLayoutParams();
            if (lp.width != w) { lp.width = w; levelBar.setLayoutParams(lp); }
            levelBar.setBackground(Ui.round(activityOpen ? C_HEAR : C_LISTEN, 0, 4, AiChat.this));
            main.postDelayed(this, 80);
        }
    };
    private android.graphics.drawable.GradientDrawable bubbleBg;

    /** Border + state colour: blue listening, green I hear you, purple answering, orange say it again. */
    private void look(int color, String text) {
        if (bubbleBg != null) bubbleBg.setStroke(Ui.dp(this, 4), color);
        if (stateV != null) { stateV.setText("  · " + text); stateV.setTextColor(color); }
    }
    private TextView stateV, youV, gemV;
    private android.widget.ScrollView talkScroll;

    private void showBubble() {
        if (bubble != null) return;
        Theme th = prefs.theme();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable g = Ui.round(0xEE101F3D, 0xFF7C4DFF, 22, this);
        g.setStroke(Ui.dp(this, 2), 0xFF7C4DFF);
        box.setBackground(g);
        bubbleBg = g;
        int p = Ui.dp(this, 14);
        box.setPadding(p, Ui.dp(this, 10), p, p);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        View orb = new View(this);
        android.graphics.drawable.GradientDrawable og = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR, new int[]{0xFFB388FF, 0xFF3A6FD8});
        og.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        orb.setBackground(og);
        head.addView(orb, new LinearLayout.LayoutParams(Ui.dp(this, 30), Ui.dp(this, 30)));
        TextView name = Ui.text(this, "  Gemini", 17, 0xFFFFFFFF, true);
        head.addView(name);
        stateV = Ui.text(this, "", 14, 0xFF9FB0D0, false);
        head.addView(stateV, new LinearLayout.LayoutParams(0, -2, 1f));
        // (Air 2026-12-09) wake word on / off right on the AI box: off = only the steering wheel's mic button wakes her
        final android.widget.Button wakeB = Ui.chip(this, "", WAKE_ON, th, null);
        final Theme wth = th;
        Runnable wakeLook = () -> {
            wakeB.setText(WAKE_ON ? "Wake word: ON" : "Wake word: OFF");
            wakeB.setTextColor(WAKE_ON ? wth.onAccent : wth.text);
            wakeB.setBackground(Ui.round(WAKE_ON ? wth.accent : wth.chip, WAKE_ON ? wth.accent : wth.line, 12, this));
        };
        wakeLook.run();
        wakeB.setOnClickListener(v -> {
            WAKE_ON = !WAKE_ON;
            prefs.setWakeOn(WAKE_ON);
            wakeLook.run();
            android.widget.Toast.makeText(this, WAKE_ON ? "Wake word on: say \"" + prefs.wakeWord() + "\" or press the wheel mic"
                    : "Wake word off: only the steering wheel mic button wakes her", android.widget.Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-2, Ui.dp(this, 40));
        wl.leftMargin = Ui.dp(this, 6);
        head.addView(wakeB, wl);
        android.widget.Button close = Ui.chip(this, "✕", false, th, v -> endChat());
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 40));
        cl.leftMargin = Ui.dp(this, 6);
        head.addView(close, cl);
        box.addView(head);
        // (Air 2026-11-28) the three modes, and the language picker for translate
        modesRow = new LinearLayout(this);
        modesRow.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.HorizontalScrollView msc = new android.widget.HorizontalScrollView(this);
        msc.setHorizontalScrollBarEnabled(false);
        msc.addView(modesRow);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-1, -2);
        ml.topMargin = Ui.dp(this, 6);
        box.addView(msc, ml);
        pickBox = new LinearLayout(this);
        pickBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(pickBox, new LinearLayout.LayoutParams(-1, -2));
        refreshModes();
        // live sound bar (Air 2026-11-22): moves with your voice the moment the microphone hears it
        android.widget.FrameLayout barBox = new android.widget.FrameLayout(this);
        barBox.setBackground(Ui.round(0x33FFFFFF, 0, 4, this));
        levelBar = new View(this);
        levelBar.setBackground(Ui.round(C_HEAR, 0, 4, this));
        barBox.addView(levelBar, new android.widget.FrameLayout.LayoutParams(0, -1));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, Ui.dp(this, 8));
        bl.topMargin = Ui.dp(this, 8);
        box.addView(barBox, bl);
        main.post(levelTick);
        // the chat text fills the box and scrolls (the box is as big as the Engine Sound window)
        LinearLayout talk = new LinearLayout(this);
        talk.setOrientation(LinearLayout.VERTICAL);
        youV = Ui.text(this, "", 18, 0xFFFFFFFF, false);
        youV.setPadding(0, Ui.dp(this, 10), 0, 0);
        talk.addView(youV);
        gemV = Ui.text(this, "Say something…", 18, 0xFFFFFFFF, false);
        gemV.setPadding(0, Ui.dp(this, 8), 0, 0);
        talk.addView(gemV);
        talkScroll = new android.widget.ScrollView(this);
        talkScroll.addView(talk);
        box.addView(talkScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        // bottom: the hint, and the move button in the corner towards the other window (like Ghost Race's → 2 / 1 ←)
        LinearLayout bottom = new LinearLayout(this);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        moveL = Ui.chip(this, "←", false, th, v -> moveTo(true));
        moveR = Ui.chip(this, "→", false, th, v -> moveTo(false));
        hintV = Ui.text(this, "", 12, 0xFF9FB0D0, false);
        hintV.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
        bottom.addView(moveL, new LinearLayout.LayoutParams(Ui.dp(this, 56), Ui.dp(this, 40)));
        bottom.addView(hintV, new LinearLayout.LayoutParams(0, -2, 1f));
        bottom.addView(moveR, new LinearLayout.LayoutParams(Ui.dp(this, 56), Ui.dp(this, 40)));
        LinearLayout.LayoutParams bol = new LinearLayout.LayoutParams(-1, -2);
        bol.topMargin = Ui.dp(this, 6);
        box.addView(bottom, bol);
        updateHint();
        try {
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            @SuppressWarnings("deprecation") int type = WindowManager.LayoutParams.TYPE_PHONE;
            // same size and place as the launcher's Engine Sound window (Air 2026-11-22); before it's known: centred
            android.content.SharedPreferences r = getSharedPreferences("chat_box", MODE_PRIVATE);
            int w = r.getInt("w", Ui.dp(this, 520)), h = r.getInt("h", Ui.dp(this, 360));
            // keep clear of a small Ghost Race window: the box takes the other side
            if (ghostMode == slot()) prefs.setAiSlot(3 - ghostMode);
            int[] sr = slotRect(slot());
            if (sr != null) { w = sr[2]; h = sr[3]; }
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, h, type,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);   // screen coordinates, like the Engine Sound window it covers (Air 2026-11-26: it sat lower, over the graph)
            if (sr != null) { lp.gravity = Gravity.TOP | Gravity.START; lp.x = sr[0]; lp.y = sr[1]; }
            else if (r.contains("x")) { lp.gravity = Gravity.TOP | Gravity.START; lp.x = r.getInt("x", 0); lp.y = r.getInt("y", 0); }
            else { lp.gravity = Gravity.CENTER; }
            wm.addView(box, lp);
            bubble = box;
            bubbleLp = lp;
            updateMoveButtons();
        } catch (Throwable e) {
            status("Gemini is listening (the chat bubble couldn't be shown)");
        }
    }


    // ---------------- modes (Air 2026-11-28): normal · keep listening · translate ----------------
    private volatile String sessionKind = "normal";
    private volatile boolean picking;      // translate chosen, the two languages not yet
    private String pickFirst;
    private LinearLayout modesRow, pickBox;
    private TextView hintV;
    private android.widget.Button moveL, moveR;
    private WindowManager.LayoutParams bubbleLp;
    private volatile int ghostMode = -1;   // Ghost Race: -1 closed, 0 big, 1 / 2 small in that window

    private boolean listenMode() { return "listen".equals(prefs.aiMode()); }
    private boolean translating() { return "translate".equals(sessionKind) && !picking; }
    private String[] pair() {
        String[] p = prefs.trPair().split("\\|");
        return p.length == 2 && !p[0].isEmpty() && !p[1].isEmpty() ? p : null;
    }
    private String pairText() { String[] p = pair(); return p == null ? "translate" : p[0] + " ⇄ " + p[1]; }
    /** which instructions the session needs now */
    private String wantKind() {
        String m = prefs.aiMode();
        if ("translate".equals(m)) return !picking && pair() != null ? "translate" : "normal";
        return "listen".equals(m) ? "listen" : "normal";
    }

    /** a fresh connection with the right instructions (what was said today is remembered) */
    private void reconnectIfNeeded() {
        if (!chatting || wantKind().equals(sessionKind)) { afterReady(); return; }
        main.removeCallbacks(noAnswer); main.removeCallbacks(hideLater);
        if (activityOpen) { activityOpen = false; dropReply = true; }
        talking = false; wakeTurn = false;
        playQ.clear();
        WebSocket s = ws;
        if (s != null && ready) { retries = 0; s.close(1000, "mode"); setState("switching…"); }
    }

    /** after (re)connecting: what this mode does first */
    private void afterReady() {
        if (!chatting || !ready) return;
        if (!wantKind().equals(sessionKind)) { reconnectIfNeeded(); return; }   // the mode changed while it was connecting
        updateHint(); refreshModes();
        if (askPair && !"translate".equals(sessionKind)) {
            askPair = false;
            WebSocket s = ws;
            try {
                if (s != null) s.send(new JSONObject().put("clientContent", new JSONObject().put("turns", new JSONArray().put(new JSONObject()
                        .put("role", "user").put("parts", new JSONArray().put(new JSONObject().put("text",
                                "[The driver switched to translate mode. Ask in one short sentence which two languages to translate between. When they answer, call set_ai_mode with mode translate and both languages.]")))))
                        .put("turnComplete", true)).toString());
            } catch (Exception ignored) { }
            return;
        }
        if ("translate".equals(sessionKind)) { if (!talking) look(C_ANSWER, pairText() + " · press the wheel mic, talk, press again"); return; }
        if ("listen".equals(sessionKind) && !talking && !speaking && playQ.isEmpty() && yesThen == null) listenTurn();
    }
    private boolean askPair;

    /** keep listening, nothing said for a while: start a fresh turn without turning the music up and down */
    private void restartListen() {
        if (!chatting) return;
        main.removeCallbacks(noAnswer);
        if (activityOpen) {
            activityOpen = false; dropReply = true;
            WebSocket s = ws;
            if (s != null && manual) s.send("{\"realtimeInput\":{\"activityEnd\":{}}}");
        }
        talking = false; wakeTurn = false;
        listenTurn();
    }

    /** keep listening: a new turn that ends by itself 1 s after you stop */
    private void listenTurn() {
        if (!chatting || talking || speaking) return;
        silentStart = true; byPress = false; autoEnd = true; wakeTurn = true;
        startTalk();
        look(C_LISTEN, "keep listening · just talk");
        main.removeCallbacks(noAnswer);
        main.postDelayed(noAnswer, 15_000);
    }

    /** a mode button, or her set_ai_mode */
    private void setMode(String m) {
        if (!chatting) return;
        prefs.setAiMode(m);
        picking = false; pickFirst = null;
        if ("translate".equals(m)) { startPicking(); return; }
        showPicker(false);
        refreshModes();
        if (!"listen".equals(m) && talking && wakeTurn && !activityOpen) goIdle();
        reconnectIfNeeded();
    }

    /** translate: the two languages first, by tapping or by voice */
    private void startPicking() {
        picking = true; pickFirst = null;
        refreshModes(); showPicker(true);
        look(C_ANSWER, "which two languages? tap them, or say them");
        askPair = true;
        if (wantKind().equals(sessionKind)) afterReady(); else reconnectIfNeeded();
    }

    private void pairChosen(String a, String b) {
        prefs.setTrPair(a, b);
        prefs.setAiMode("translate");
        picking = false; askPair = false; pickFirst = null;
        showPicker(false); refreshModes();
        if (talking) goIdle();
        reconnectIfNeeded();
    }

    private JSONObject setModeTool(JSONObject a) throws Exception {
        String m = a.optString("mode", "").toLowerCase(java.util.Locale.US);
        final String mode = m.contains("trans") || m.contains("แปล") ? "translate" : m.contains("listen") || m.contains("ฟัง") ? "listen" : "normal";
        if ("translate".equals(mode)) {
            String l1 = a.optString("language1", "").trim(), l2 = a.optString("language2", "").trim();
            if (l1.isEmpty() || l2.isEmpty()) {
                main.post(() -> { prefs.setAiMode("translate"); picking = true; refreshModes(); showPicker(true); });
                return new JSONObject().put("ok", false).put("result", "ask the driver which two languages, then call set_ai_mode again with both");
            }
            final String x = cap(l1), y = cap(l2);
            main.postDelayed(() -> pairChosen(x, y), 3500);   // after she has said OK
            return new JSONObject().put("ok", true).put("result", "translate mode " + x + " and " + y + " starts in a few seconds: the driver presses the wheel mic, talks, presses again");
        }
        main.postDelayed(() -> setMode(mode), 3500);
        return new JSONObject().put("ok", true).put("result", ("listen".equals(mode) ? "keep listening mode" : "normal mode") + " in a few seconds");
    }
    private boolean modeHandled;
    /** "translator mode" / "โหมดแปลภาษา" → translate, "keep listening mode" → listen, "normal mode" / "โหมดปกติ" → normal */
    private String modeWords(String t) {
        String m = modeWords0(t);
        // already in that mode: nothing to switch (and her answer isn't dropped)
        if (m != null && m.equals(prefs.aiMode()) && !("translate".equals(m) && (picking || pair() == null || !"translate".equals(sessionKind)))
                && !("translate".equals(m) && langsIn(t.toLowerCase(java.util.Locale.US)).size() >= 2)) return null;
        return m;
    }
    private String modeWords0(String t) {
        String x = t.toLowerCase(java.util.Locale.US);
        // (Air 2026-11-29: "return to normal mode" was translated) in translate mode only clear ways out count
        if (translating()) {
            if (x.contains("normal mode") || x.contains("โหมดปกติ") || x.contains("stop translat") || x.contains("exit translat")
                    || x.contains("end translat") || x.contains("หยุดแปล") || x.contains("เลิกแปล") || x.contains("ออกจากโหมดแปล")) return "normal";
            if (x.contains("keep listening mode") || x.contains("โหมดฟังตลอด")) return "listen";
            return null;
        }
        boolean modeWord = x.contains("mode") || x.contains("โหมด") || x.contains("open") || x.contains("เปิด") || x.contains("switch") || x.contains("เปลี่ยน");
        // (Air 2026-11-29: "translate from English to Thai" didn't pick the languages) two languages named while choosing,
        // or with "translate", choose them straight away
        int langs = langsIn(x).size();
        if (picking && langs >= 2) return "translate";
        if ((x.contains("translat") || x.contains("interpret") || x.contains("แปล") || x.contains("ทรานส") || x.contains("แทรนส")) && (modeWord || langs >= 2)) return "translate";
        // (Air 2026-11-29: "เปิด mode keep listening" didn't switch) English words in a Thai sentence come back written in
        // English or in Thai letters ("คีพลิสเซนนิ่ง"): any spelling of "listen" / "keep" with a mode word counts
        boolean listenWord = x.contains("listen") || x.contains("ลิสเซ") || x.contains("ลิสเท") || x.contains("ลิสซึ") || x.contains("ลิซึ")
                || x.contains("ลิสเต") || x.contains("ลิซเซ") || x.contains("คีพ") || x.contains("คีป");
        if (x.contains("keep listening") || x.contains("always listen") || x.contains("ฟังตลอด") || x.contains("โหมดฟัง") || (listenWord && (x.contains("mode") || x.contains("โหมด") || x.contains("โหม")))) return "listen";
        if ((x.contains("normal") || x.contains("ปกติ") || x.contains("นอร์มอล") || x.contains("นอมอล")) && modeWord) return "normal";
        return null;
    }
    private static final String[][] LANG_WORDS = {{"English", "english", "อังกฤษ"}, {"Thai", "thai", "ไทย"}, {"Chinese", "chinese", "จีน"},
            {"Japanese", "japanese", "ญี่ปุ่น"}, {"Korean", "korean", "เกาหลี"}, {"Lao", "lao", "ลาว"}, {"Burmese", "burmese", "พม่า"},
            {"Khmer", "khmer", "เขมร"}, {"Vietnamese", "vietnam", "เวียดนาม"}, {"Malay", "malay", "มาเลย์"}, {"Indonesian", "indonesia", "อินโดนีเซีย"},
            {"Hindi", "hindi", "ฮินดี"}, {"French", "french", "ฝรั่งเศส"}, {"German", "german", "เยอรมัน"}, {"Spanish", "spanish", "สเปน"},
            {"Russian", "russian", "รัสเซีย"}, {"Arabic", "arabic", "อาหรับ"}};
    /** the languages named in what was said, in the order said */
    private static java.util.TreeMap<Integer, String> langsIn(String x) {
        java.util.TreeMap<Integer, String> found = new java.util.TreeMap<>();
        for (String[] l : LANG_WORDS) {
            int i = x.indexOf(l[1]); if (i < 0) i = x.indexOf(l[2]);
            if (i >= 0) found.put(i, l[0]);
        }
        return found;
    }
    private void applyModeWords(String said) {
        String m = modeWords(said);
        if (m == null || !chatting) return;
        modeHandled = true;
        // her own reply to these words is dropped: the switch is done here
        if (translating()) {   // her translation of it may already be on its way: silence it (a new connection follows)
            dropReply = true;
            AudioTrack t = track;
            if (t != null) try { t.pause(); t.flush(); t.play(); } catch (Throwable ignored) { }
        }
        if (activityOpen) {
            activityOpen = false; dropReply = true;
            WebSocket s = ws;
            if (s != null && manual) s.send("{\"realtimeInput\":{\"activityEnd\":{}}}");
        }
        playQ.clear();
        talking = false; wakeTurn = false; main.removeCallbacks(noAnswer);
        if ("translate".equals(m)) {
            // the two languages in the same sentence ("translator mode English and Thai"), in the order said
            java.util.TreeMap<Integer, String> found = langsIn(said.toLowerCase(java.util.Locale.US));
            // "แปลภาษา" itself isn't a language; "ภาษาไทย" is
            if (found.size() >= 2) {
                java.util.Iterator<String> it = found.values().iterator();
                final String a = it.next(), b = it.next();
                main.postDelayed(() -> pairChosen(a, b), 600);
                return;
            }
            prefs.setAiMode("translate");
            picking = true; pickFirst = null;
            refreshModes(); showPicker(true);
            look(C_ANSWER, "which two languages? tap them, or say them");
            main.postDelayed(() -> { askPair = true; afterReady(); }, 2500);   // after her dropped reply has ended
            return;
        }
        final String mm = m;
        main.postDelayed(() -> setMode(mm), 600);
    }

    private static String cap(String t) { return t.isEmpty() ? t : Character.toUpperCase(t.charAt(0)) + t.substring(1); }

    private static final String[][] LANGS = {{"English", "English"}, {"Thai", "ไทย"}, {"Chinese", "中文"}, {"Japanese", "日本語"},
            {"Korean", "한국어"}, {"Lao", "ລາວ"}, {"Burmese", "မြန်မာ"}, {"Khmer", "ខ្មែរ"}, {"Vietnamese", "Tiếng Việt"}, {"Malay", "Melayu"},
            {"Indonesian", "Indonesia"}, {"Hindi", "हिन्दी"}, {"French", "Français"}, {"German", "Deutsch"}, {"Spanish", "Español"},
            {"Russian", "Русский"}, {"Arabic", "العربية"}};

    private void refreshModes() {
        if (modesRow == null) return;
        Theme th = prefs.theme();
        modesRow.removeAllViews();
        String m = prefs.aiMode();
        String[][] ms = {{"normal", "💬 Normal"}, {"listen", "👂 Keep listening"}, {"translate", "🌐 Translate"}};
        for (String[] x : ms) {
            android.widget.Button b = Ui.chip(this, x[1], x[0].equals(m), th, v -> setMode(x[0]));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(this, 40));
            lp.rightMargin = Ui.dp(this, 6);
            modesRow.addView(b, lp);
        }
        if ("translate".equals(m) && !picking && pair() != null) {
            android.widget.Button b = Ui.chip(this, pairText(), true, th, v -> startPicking());
            modesRow.addView(b, new LinearLayout.LayoutParams(-2, Ui.dp(this, 40)));
        }
        if (bubbleBg != null && "translate".equals(m)) bubbleBg.setStroke(Ui.dp(this, 4), C_REPEAT);
    }

    private void showPicker(boolean on) {
        if (pickBox == null) return;
        pickBox.removeAllViews();
        if (!on) return;
        Theme th = prefs.theme();
        pickBox.addView(Ui.text(this, pickFirst == null ? "Tap the first language" : pickFirst + " ⇄ … tap the second language", 14, 0xFFFF8A1F, true));
        android.widget.HorizontalScrollView sc = new android.widget.HorizontalScrollView(this);
        LinearLayout row = new LinearLayout(this);
        for (String[] l : LANGS) {
            android.widget.Button b = Ui.chip(this, l[1], l[0].equals(pickFirst), th, v -> {
                if (pickFirst == null) { pickFirst = l[0]; showPicker(true); }
                else if (!pickFirst.equals(l[0])) pairChosen(pickFirst, l[0]);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(this, 40));
            lp.rightMargin = Ui.dp(this, 6);
            row.addView(b, lp);
        }
        sc.addView(row);
        pickBox.addView(sc);
    }

    private void updateHint() {
        if (hintV == null) return;
        String m = prefs.aiMode();
        hintV.setText("listen".equals(m) ? "always listening · answers 1 s after you stop · say \"close\" or double press to end"
                : "translate".equals(m) ? "press the wheel mic, talk, press again = translate · ✕ or double press closes"
                : "press the wheel mic to talk · double press or ✕ closes");
    }

    // ---------------- left / right (Air 2026-11-28) ----------------
    private int slot() { int s = prefs.aiSlot(); return s == 1 ? 1 : 2; }
    /** {x, y, w, h} of window 1 (Info) or 2 (Engine Sound), as the launcher last laid them out */
    private int[] slotRect(int s) {
        android.content.SharedPreferences r = getSharedPreferences("chat_box", MODE_PRIVATE);
        String k = s == 1 ? "1" : "";
        if (!r.contains("x" + k)) return null;
        return new int[]{r.getInt("x" + k, 0), r.getInt("y" + k, 0), r.getInt("w" + k, 0), r.getInt("h" + k, 0)};
    }
    private boolean onLeft() {
        int[] a = slotRect(slot()), b = slotRect(3 - slot());
        return a != null && b != null && a[0] < b[0];
    }
    private void moveTo(boolean left) {
        int[] one = slotRect(1), two = slotRect(2);
        if (one == null || two == null) return;
        int to = (one[0] < two[0]) == left ? 1 : 2;
        if (to == slot()) { placeBubble(); return; }
        prefs.setAiSlot(to);
        // a small Ghost Race window on that side swaps over to the other one
        if (ghostMode == to) try { sendBroadcast(new Intent(GhostActivity.ACTION_MOVE).setPackage(getPackageName()).putExtra("slot", 3 - to)); } catch (Throwable ignored) { }
        placeBubble();
    }
    private void placeBubble() {
        if (bubble == null || bubbleLp == null) return;
        int[] r = slotRect(slot());
        if (r == null) return;
        bubbleLp.gravity = Gravity.TOP | Gravity.START;
        bubbleLp.x = r[0]; bubbleLp.y = r[1]; bubbleLp.width = r[2]; bubbleLp.height = r[3];
        try { ((WindowManager) getSystemService(WINDOW_SERVICE)).updateViewLayout(bubble, bubbleLp); } catch (Throwable ignored) { }
        updateMoveButtons();
    }
    private void updateMoveButtons() {
        if (moveL == null) return;
        boolean known = slotRect(1) != null && slotRect(2) != null, left = onLeft();
        moveR.setVisibility(known && left ? View.VISIBLE : View.GONE);    // on the left: → at the bottom right
        moveL.setVisibility(known && !left ? View.VISIBLE : View.GONE);   // on the right: ← at the bottom left
    }
    private final android.content.BroadcastReceiver ghostRx = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            ghostMode = i.getIntExtra("mode", -1);
            // Ghost Race moved onto the box's side: the box goes to the other one
            if ((ghostMode == 1 || ghostMode == 2) && ghostMode == slot()) { prefs.setAiSlot(3 - ghostMode); placeBubble(); }
        }
    };

    private String translateSetup(String model, boolean quickEnd) {
        try {
            String[] p = pair();
            String a = p[0], b = p[1];
            JSONObject voice = new JSONObject().put("prebuiltVoiceConfig", new JSONObject().put("voiceName", prefs.aiVoice()));
            JSONObject gen = new JSONObject().put("responseModalities", new JSONArray().put("AUDIO"))
                    .put("speechConfig", new JSONObject().put("voiceConfig", voice));
            JSONObject sys = new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text",
                    "You are a live interpreter between " + a + " and " + b + ", nothing else. When you hear " + a + ", say the same thing in " + b
                            + ". When you hear " + b + ", say the same thing in " + a + ". Say ONLY the translation, in the first person, exactly as meant:"
                            + " no introductions, no comments, no answers to questions (a question is translated as a question), no 'he says'."
                            + " Keep names, numbers and places. If you hear only noise or music, say nothing.")));
            JSONObject setup = new JSONObject().put("model", model).put("generationConfig", gen).put("systemInstruction", sys)
                    .put("inputAudioTranscription", new JSONObject()).put("outputAudioTranscription", new JSONObject());
            if (quickEnd) setup.put("realtimeInputConfig", new JSONObject().put("automaticActivityDetection", new JSONObject().put("disabled", true)));
            return new JSONObject().put("setup", setup).toString();
        } catch (Exception e) { return "{}"; }
    }

    private void hideBubble() {
        if (bubble == null) return;
        try { ((WindowManager) getSystemService(WINDOW_SERVICE)).removeView(bubble); } catch (Throwable ignored) { }
        bubble = null;
        bubbleLp = null;
        levelBar = null; modesRow = null; pickBox = null; hintV = null; moveL = null; moveR = null;
        main.removeCallbacks(levelTick);
    }

    private void setState(String s) { if (stateV != null) stateV.setText("  · " + s); }

    private void showText() {
        if (youV == null) return;
        android.text.SpannableStringBuilder a = new android.text.SpannableStringBuilder();
        if (you.length() > 0) {
            a.append(translating() ? "🎙 heard: " : "You: ", new android.text.style.ForegroundColorSpan(translating() ? 0xFFFF8A1F : 0xFF9FB0D0), 0);
            a.append(you.toString().trim());
        }
        youV.setText(a);
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder();
        if (gem.length() > 0) {
            b.append(translating() ? "🔊 said: " : "Gemini: ", new android.text.style.ForegroundColorSpan(translating() ? 0xFFFF8A1F : 0xFFB388FF), 0);
            b.append(gem.toString().trim());
        }
        if (lastAction.length() > 0) b.append(b.length() > 0 ? "\n" : "").append("✓ " + lastAction, new android.text.style.ForegroundColorSpan(0xFF2EE59D), 0);
        gemV.setText(b);
        if (talkScroll != null) talkScroll.post(() -> talkScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void status(String s) { main.post(() -> android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show()); }

    private void beep() {
        try {
            android.media.ToneGenerator t = new android.media.ToneGenerator(AudioManager.STREAM_MUSIC, 60);
            t.startTone(android.media.ToneGenerator.TONE_PROP_ACK, 150);
            main.postDelayed(t::release, 400);
        } catch (Throwable ignored) { }
    }

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) { } }
}
