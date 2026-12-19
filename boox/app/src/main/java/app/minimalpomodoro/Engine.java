package app.minimalpomodoro;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Ablauf des Timers. Der Zustand liegt komplett in den Einstellungen und hängt nur an der
 * Uhrzeit: Beendet Android die App, geht nichts verloren.
 *
 * Phasen: idle -> focus -> choice (Start | Break) -> pick (Short | Long) -> break -> idle
 */
final class Engine {
    private static final List<Runnable> listeners = new ArrayList<>();
    private static final Handler main = new Handler(Looper.getMainLooper());

    private Engine() {}

    static void listen(Runnable r) {
        if (!listeners.contains(r)) listeners.add(r);
    }

    static void unlisten(Runnable r) {
        listeners.remove(r);
    }

    /** Oberfläche und Fenster neu zeichnen, immer im Hauptthread. */
    static void notifyChanged() {
        main.post(() -> {
            for (Runnable r : new ArrayList<>(listeners)) r.run();
        });
    }

    static String phase(Context c) {
        return Store.prefs(c).getString("phase", "idle");
    }

    static boolean running(Context c) {
        return Store.prefs(c).getBoolean("running", false);
    }

    static boolean timing(Context c) {
        return phase(c).equals("focus") || phase(c).equals("break");
    }

    static long end(Context c) {
        return Store.prefs(c).getLong("end", 0);
    }

    static long remaining(Context c) {
        return Math.max(0, running(c) ? end(c) - System.currentTimeMillis()
                : Store.prefs(c).getLong("remaining", 0));
    }

    static boolean longDue(Context c) {
        int every = Store.prefs(c).getInt("long_every", 4);
        return every > 0 && Store.prefs(c).getInt("focus_count", 0) >= every;
    }

    /** Lernzeit heute inklusive des laufenden Pomodoros. */
    static double todayMinutes(Context c) {
        double m = Store.todayMinutes(c);
        if (phase(c).equals("focus"))
            m += (Store.prefs(c).getLong("duration", 0) - remaining(c)) / 60000.0;
        return m;
    }

    // ------------------------------------------------------------ Aktionen --

    static synchronized void act(Context c, String name) {
        // Ein schon abgelaufener Timer endet zuerst; der Tipp galt noch der alten Anzeige
        if (finishIfDue(c)) return;
        String phase = phase(c);
        SharedPreferences.Editor e = Store.prefs(c).edit();
        switch (name) {
            case "start":
                if (timing(c)) return;
                begin(e, "focus", Store.minutes(c, "focus"));
                e.putString("focus_task", Store.activeTask(c)).putLong("started", System.currentTimeMillis());
                break;
            case "break":
                e.putString("phase", "pick");
                break;
            case "back":
                e.putString("phase", "choice");
                break;
            case "short":
            case "long":
                if (timing(c)) return;
                begin(e, "break", Store.minutes(c, name));
                if (name.equals("long")) e.putInt("focus_count", 0);
                break;
            case "pause":
                if (!running(c)) return;
                e.putLong("remaining", remaining(c)).putBoolean("running", false);
                break;
            case "resume":
                if (!timing(c) || running(c)) return;
                e.putLong("end", System.currentTimeMillis() + remaining(c)).putBoolean("running", true);
                break;
            case "stop":
                if (!phase.equals("focus")) return;
                long done = Store.prefs(c).getLong("duration", 0) - remaining(c);
                if (done >= 60_000) log(c, done, System.currentTimeMillis(), false);
                e.putString("phase", "idle").putBoolean("running", false);
                break;
            case "skip":
                e.putString("phase", "idle").putBoolean("running", false);
                break;
            default:
                throw new IllegalArgumentException(name);
        }
        e.commit();
        apply(c);
        if (name.equals("stop")) Sync.start(c);
    }

    private static void begin(SharedPreferences.Editor e, String phase, float minutes) {
        long ms = Math.round(minutes * 60_000.0);
        e.putString("phase", phase).putBoolean("running", true).putLong("duration", ms)
                .putLong("end", System.currentTimeMillis() + ms);
    }

    private static void log(Context c, long ms, long endMs, boolean done) {
        SharedPreferences p = Store.prefs(c);
        Store.addSession(c, local(p.getLong("started", endMs - ms)), local(endMs), ms / 60000.0,
                p.getString("focus_task", Store.activeTask(c)), done, false);
    }

    private static LocalDateTime local(long ms) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault());
    }

    /** Abgelaufenen Timer beenden: genau einmal, egal ob Wecker, Dienst oder App es zuerst merkt. */
    static synchronized boolean finishIfDue(Context c) {
        if (!timing(c) || !running(c) || remaining(c) > 0) return false;
        boolean focus = phase(c).equals("focus");
        SharedPreferences p = Store.prefs(c);
        long end = end(c);
        if (focus) log(c, p.getLong("duration", 0), end, true);
        p.edit().putString("phase", focus ? "choice" : "idle").putBoolean("running", false)
                .putBoolean("hidden", false)   // Fenster als Signal wieder zeigen
                .putInt("focus_count", p.getInt("focus_count", 0) + (focus ? 1 : 0)).commit();
        apply(c);
        // Lief er schon vor Längerem ab (Gerät war aus), nicht mehr klingeln
        if (p.getBoolean("sound", true) && System.currentTimeMillis() - end < 120_000) Chime.play(c, focus);
        if (focus) Sync.start(c);
        return true;
    }

    /** Wecker, Dienst und Anzeigen an den gespeicherten Zustand anpassen. */
    static void apply(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        PendingIntent alarm = PendingIntent.getBroadcast(c, 1, new Intent(c, AlarmReceiver.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        if (timing(c) && running(c)) {
            PendingIntent show = PendingIntent.getActivity(c, 2, new Intent(c, MainActivity.class),
                    PendingIntent.FLAG_IMMUTABLE);
            try {
                // als echter Wecker: kommt auch im Energiesparmodus pünktlich
                am.setAlarmClock(new AlarmManager.AlarmClockInfo(end(c), show), alarm);
            } catch (SecurityException e) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, end(c), alarm);
            }
        } else {
            am.cancel(alarm);
        }
        TimerService.update(c);
        notifyChanged();
    }
}
