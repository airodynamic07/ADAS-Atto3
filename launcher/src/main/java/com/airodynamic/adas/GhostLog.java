package com.airodynamic.adas;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Ghost Race's own log (Air 2026-12-10: map 2 frames/s, then Ghost Race restarted in a broken layout and no log to
 * check). Written by Ghost Race's process (":ghost") every 30 s and at every open / close / crash; read by Settings in
 * the launcher's process, so it is a plain file (both processes see the same file, unlike saved settings).
 * Settings → Developer → Ghost Race log shows it, newest first, to photograph for Claude.
 */
final class GhostLog {
    private static final String NAME = "ghost-log.txt";
    private static final long MAX = 400_000, KEEP = 200_000;

    private GhostLog() { }

    static synchronized void add(Context c, String line) {
        try {
            File f = new File(c.getFilesDir(), NAME);
            if (f.length() > MAX) trim(f);
            String t = new SimpleDateFormat("d MMM HH:mm:ss", Locale.US).format(new Date());
            try (FileOutputStream o = new FileOutputStream(f, true)) {
                o.write((t + " · " + line.replace('\n', ' ') + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) { }
    }

    /** keep only the newest part of the file */
    private static void trim(File f) throws Exception {
        byte[] tail;
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            long start = Math.max(0, r.length() - KEEP);
            r.seek(start);
            tail = new byte[(int) (r.length() - start)];
            r.readFully(tail);
        }
        int cut = 0;
        while (cut < tail.length && tail[cut] != '\n') cut++;   // start at a whole line
        try (FileOutputStream o = new FileOutputStream(f, false)) {
            if (cut < tail.length) o.write(tail, cut + 1, tail.length - cut - 1);
        }
    }

    /** the newest lines first, at most n */
    static String text(Context c, int n) {
        try {
            File f = new File(c.getFilesDir(), NAME);
            if (!f.exists()) return "";
            List<String> lines = new ArrayList<>();
            for (String l : new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("\n"))
                if (!l.isEmpty()) lines.add(l);
            Collections.reverse(lines);
            return android.text.TextUtils.join("\n", lines.subList(0, Math.min(n, lines.size())));
        } catch (Throwable e) { return "Couldn't read the log: " + e; }
    }

    static void clear(Context c) {
        //noinspection ResultOfMethodCallIgnored
        new File(c.getFilesDir(), NAME).delete();
    }
}
