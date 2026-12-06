package com.airodynamic.adas;

import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;

/**
 * (Air 2026-12-06: "the bar's km and time don't move and the drive line cuts corners while Netflix is on")
 * With another app in front, Android gives a background app a GPS fix only a few times an hour. While Ghost Race
 * is hidden behind another app this keeps it a foreground app ("Ghost Race is recording"), so GPS keeps coming
 * every second. It runs in Ghost Race's own process and stops when Ghost Race comes back or closes.
 */
public class GhostKeep extends Service {
    static void start(Context c) { try { c.startService(new Intent(c, GhostKeep.class)); } catch (Throwable ignored) { } }
    static void stop(Context c) { try { c.stopService(new Intent(c, GhostKeep.class)); } catch (Throwable ignored) { } }

    @SuppressWarnings("deprecation")
    @Override public int onStartCommand(Intent i, int flags, int id) {
        try {
            Notification n = new Notification.Builder(this)
                    .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                    .setContentTitle("Ghost Race is recording")
                    .setContentText("GPS stays on while another app is in front")
                    .setOngoing(true)
                    .build();
            startForeground(4711, n);
        } catch (Throwable ignored) { }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() { try { stopForeground(true); } catch (Throwable ignored) { } super.onDestroy(); }
    @Override public IBinder onBind(Intent i) { return null; }
}
