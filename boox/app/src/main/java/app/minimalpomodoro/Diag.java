package app.minimalpomodoro;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** Protokoll für Fehlersuche: Wann lief der Dienst, warum hat Android die App beendet. */
final class Diag {
    private static final String NAME = "ereignisse.log";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd.MM. HH:mm:ss");

    private Diag() {}

    static synchronized void log(Context c, String message) {
        Log.i("Pomodoro", message);
        File f = new File(c.getFilesDir(), NAME);
        try {
            if (f.length() > 48_000) {   // klein halten: nur das Ende behalten
                String all = Store.read(c, NAME, "");
                Store.write(c, NAME, all.substring(all.indexOf('\n', all.length() - 24_000) + 1));
            }
            try (FileWriter w = new FileWriter(f, true)) {
                w.write(LocalDateTime.now().format(TIME) + "  " + message + "\n");
            }
        } catch (IOException | RuntimeException e) {
            Log.w("Pomodoro", "Protokoll", e);
        }
    }

    static String tail(Context c, int lines) {
        String all = Store.read(c, NAME, "").trim();
        int at = all.length();
        for (int n = 0; n < lines && at > 0; n++) at = all.lastIndexOf('\n', at - 1);
        return all.substring(Math.max(0, at + 1));
    }

    /** Einmal pro Prozess: Abstürze festhalten und melden, wie der letzte Prozess endete. */
    static void processStarted(Context c) {
        Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            StringWriter s = new StringWriter();
            e.printStackTrace(new PrintWriter(s));
            String trace = s.toString();
            log(c, "ABSTURZ in " + t.getName() + ": " + trace.substring(0, Math.min(1500, trace.length())));
            if (old != null) old.uncaughtException(t, e);
        });
        log(c, "App-Prozess gestartet (" + Build.MODEL + ", Android " + Build.VERSION.RELEASE + ", Phase " + Engine.phase(c) + (Engine.running(c) ? ", läuft" : "") + ")");
        if (Build.VERSION.SDK_INT < 30) return;
        try {
            List<ApplicationExitInfo> exits = c.getSystemService(ActivityManager.class)
                    .getHistoricalProcessExitReasons(c.getPackageName(), 0, 5);
            long seen = Store.prefs(c).getLong("exit_seen", 0), newest = seen;
            for (int i = exits.size() - 1; i >= 0; i--) {
                ApplicationExitInfo x = exits.get(i);
                if (x.getTimestamp() <= seen) continue;
                newest = Math.max(newest, x.getTimestamp());
                // Stopp durch ein anderes Programm (nicht Update oder Rechteänderung): Schutz anbieten
                if (x.getReason() == ApplicationExitInfo.REASON_USER_REQUESTED
                        && String.valueOf(x.getDescription()).contains("from pid"))
                    Store.prefs(c).edit().putBoolean("force_stopped", true).commit();
                log(c, "Vorher beendet um " + LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(
                        x.getTimestamp()), java.time.ZoneId.systemDefault()).format(TIME)
                        + ": " + reason(x.getReason()) + " (Wichtigkeit " + x.getImportance()
                        + (x.getDescription() == null ? "" : ", " + x.getDescription()) + ")");
            }
            if (newest != seen) Store.prefs(c).edit().putLong("exit_seen", newest).apply();
        } catch (RuntimeException e) {
            log(c, "Endgrund nicht lesbar: " + e);
        }
    }

    private static String reason(int r) {
        switch (r) {
            case 1: return "hat sich selbst beendet";
            case 2: return "vom System beendet (Signal)";
            case 3: return "zu wenig Arbeitsspeicher";
            case 4: return "Absturz";
            case 5: return "Absturz (nativ)";
            case 6: return "hing (ANR)";
            case 7: return "Startfehler";
            case 8: return "Berechtigung geändert";
            case 9: return "zu viel Akku/CPU verbraucht";
            case 10: return "gestoppt (Stopp erzwingen oder Update)";
            case 11: return "vom Nutzer gestoppt";
            case 12: return "abhängiger Prozess beendet";
            case 13: return "sonstiger Systemgrund";
            case 14: return "eingefroren";
            case 15: case 16: return "App aktualisiert";
            default: return "Grund " + r;
        }
    }
}
