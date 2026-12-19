package app.minimalpomodoro;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Einstellungen und Lernzeiten auf dem Gerät. */
final class Store {
    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final String DEFAULT_TASKS =
            "[{\"id\":\"study\",\"name\":\"study\",\"goal\":0},{\"id\":\"work\",\"name\":\"work\",\"goal\":0}]";

    private Store() {}

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences("pomodoro", Context.MODE_PRIVATE);
    }

    /** Dauer in Minuten für "focus", "short" oder "long". */
    static float minutes(Context c, String key) {
        return prefs(c).getFloat(key, key.equals("focus") ? 25 : key.equals("short") ? 5 : 15);
    }

    // ------------------------------------------------------------ Dateien --

    private static File file(Context c, String name) {
        return new File(c.getApplicationContext().getFilesDir(), name);
    }

    static synchronized String read(Context c, String name, String def) {
        File f = file(c, name);
        if (!f.exists()) return def;
        try {
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            // nie "leer" annehmen: das nächste Speichern würde sonst alles überschreiben
            throw new IllegalStateException("Lesen fehlgeschlagen: " + name, e);
        }
    }

    /** Erst daneben schreiben, dann umbenennen: ein Absturz hinterlässt nie eine halbe Datei. */
    static synchronized void write(Context c, String name, String text) {
        File tmp = file(c, name + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (IOException e) {
            throw new IllegalStateException("Speichern fehlgeschlagen: " + name, e);
        }
        if (!tmp.renameTo(file(c, name))) throw new IllegalStateException("Speichern fehlgeschlagen: " + name);
    }

    static JSONArray array(String text) {
        try {
            return new JSONArray(text);
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    static JSONObject remote(Context c) {
        try {
            return new JSONObject(read(c, "remote.json", "{}"));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    // ----------------------------------------------------------- Einträge --

    static JSONArray ownSessions(Context c) {
        return array(read(c, "sessions.json", "[]"));
    }

    static JSONArray ownDeleted(Context c) {
        return array(read(c, "deleted.json", "[]"));
    }

    static synchronized void addSession(Context c, LocalDateTime start, LocalDateTime end, double min,
                                        String task, boolean done, boolean manual) {
        try {
            JSONObject o = new JSONObject()
                    .put("id", UUID.randomUUID().toString().replace("-", "").substring(0, 16))
                    .put("start", start.format(FORMAT)).put("end", end.format(FORMAT))
                    .put("min", Math.round(min * 100) / 100.0).put("task", task).put("done", done);
            if (manual) o.put("manual", true);
            write(c, "sessions.json", ownSessions(c).put(o).toString());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Eigene Einträge entfernen, fremde nur als gelöscht vermerken (der Sync verteilt das). */
    static synchronized void delete(Context c, Entry e) {
        if (e.device != null) {
            write(c, "deleted.json", ownDeleted(c).put(e.id).toString());
            return;
        }
        JSONArray all = ownSessions(c), keep = new JSONArray();
        for (int i = 0; i < all.length(); i++)
            if (!e.id.equals(all.optJSONObject(i).optString("id"))) keep.put(all.optJSONObject(i));
        write(c, "sessions.json", keep.toString());
    }

    /** Alle Einträge dieses und der anderen Geräte, ohne gelöschte. */
    static synchronized List<Entry> entries(Context c) {
        Set<String> deleted = new HashSet<>();
        collect(ownDeleted(c), deleted);
        JSONObject remote = remote(c);
        List<JSONObject> others = new ArrayList<>();
        for (Iterator<String> it = remote.keys(); it.hasNext(); ) {
            JSONObject f = remote.optJSONObject(it.next());
            JSONObject data = f == null ? null : f.optJSONObject("data");
            if (data == null) continue;
            others.add(data);
            collect(data.optJSONArray("deleted"), deleted);
        }
        List<Entry> out = new ArrayList<>();
        parse(ownSessions(c), null, deleted, out);
        for (JSONObject data : others)
            parse(data.optJSONArray("sessions"), data.optString("device", "anderes Gerät"), deleted, out);
        return out;
    }

    private static void collect(JSONArray ids, Set<String> into) {
        for (int i = 0; ids != null && i < ids.length(); i++) into.add(ids.optString(i));
    }

    private static void parse(JSONArray a, String device, Set<String> deleted, List<Entry> out) {
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null || deleted.contains(o.optString("id"))) continue;
            try {
                String kind = o.optBoolean("manual") ? "manuell" : o.optBoolean("recovered")
                        ? "wiederhergestellt" : o.optBoolean("done") ? "Pomodoro" : "gestoppt";
                out.add(new Entry(o.optString("id"), LocalDateTime.parse(o.getString("start")),
                        o.getDouble("min"), o.optString("task"), kind, device));
            } catch (JSONException | DateTimeException e) {
                // unlesbaren Eintrag überspringen
            }
        }
    }

    static double todayMinutes(Context c) {
        return Stats.day(Stats.daily(entries(c), null), LocalDate.now());
    }

    // ----------------------------------------------------------- Aufgaben --

    static JSONArray tasks(Context c) {
        JSONArray a = array(prefs(c).getString("tasks", "[]"));
        return a.length() > 0 ? a : array(DEFAULT_TASKS);
    }

    /** Hier bearbeitete Aufgaben; über den Zeitstempel gewinnt beim Sync die neueste Version. */
    static void editTasks(Context c, JSONArray tasks) {
        setTasks(c, tasks, System.currentTimeMillis() / 1000.0);
    }

    static void setTasks(Context c, JSONArray tasks, double updated) {
        prefs(c).edit().putString("tasks", tasks.toString())
                .putString("tasks_updated", Double.toString(updated)).commit();
    }

    static double tasksUpdated(Context c) {
        return Double.parseDouble(prefs(c).getString("tasks_updated", "0"));
    }

    static String activeTask(Context c) {
        String id = prefs(c).getString("task", "study");
        JSONArray a = tasks(c);
        for (int i = 0; i < a.length(); i++)
            if (id.equals(a.optJSONObject(i).optString("id"))) return id;
        return a.optJSONObject(0).optString("id");
    }

    static String taskName(Context c, String id) {
        JSONArray a = tasks(c);
        for (int i = 0; i < a.length(); i++)
            if (a.optJSONObject(i).optString("id").equals(id)) return a.optJSONObject(i).optString("name");
        return id;
    }
}
