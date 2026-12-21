package app.minimalpomodoro;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Abgleich über das private GitHub-Repo. Format und Regeln wie in pomodoro_sync.py. */
final class Sync {
    static final String REPO_NAME = "pomodoro-sync";
    static final String NEW_REPO_URL = "https://github.com/new?name=" + REPO_NAME
            + "&visibility=private&description=Pomodoro-Lernzeiten";
    static final String NEW_TOKEN_URL = "https://github.com/settings/personal-access-tokens/new"
            + "?name=Pomodoro-Boox&description=Pomodoro-Sync&expires_in=366&contents=write";
    static String api = "https://api.github.com";   // ändert nur der Debug-Build (Tests)

    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean queued = new AtomicBoolean();
    static volatile boolean busy;

    private Sync() {}

    /** Fehler mit einer Meldung, die direkt angezeigt wird. */
    private static final class Problem extends Exception {
        Problem(String message) {
            super(message);
        }
    }

    private static final class Http extends Exception {
        final int code;

        Http(int code) {
            super("HTTP " + code);
            this.code = code;
        }
    }

    static boolean connected(Context c) {
        return !Store.prefs(c).getString("token", "").isEmpty();
    }

    /** Im Hintergrund abgleichen; wartet schon ein Lauf, genügt der. */
    static void start(Context context) {
        Context c = context.getApplicationContext();
        if (!connected(c) || !queued.compareAndSet(false, true)) return;
        worker.execute(() -> {
            queued.set(false);
            String token = Store.prefs(c).getString("token", "");
            if (token.isEmpty()) return;
            busy = true;
            Engine.notifyChanged();
            String error = "";
            try {
                run(c, token);
            } catch (Problem e) {
                error = e.getMessage();
            } catch (Http e) {
                error = e.code == 401 ? "Der Schlüssel ist ungültig oder abgelaufen. Bitte neu verbinden."
                        : e.code == 403 ? "GitHub lehnt den Zugriff ab. Der Schlüssel braucht "
                        + "„Contents: Read and write“."
                        : "GitHub meldet Fehler " + e.code + ".";
            } catch (IOException e) {
                error = "Keine Verbindung. Der nächste Abgleich holt es nach.";
            } catch (JSONException | RuntimeException e) {
                Log.e("Pomodoro", "Sync", e);
                error = "Unerwartete Antwort von GitHub.";
            }
            SharedPreferences.Editor ed = Store.prefs(c).edit().putString("sync_error", error);
            if (error.isEmpty()) ed.putLong("sync_last", System.currentTimeMillis());
            ed.commit();
            busy = false;
            Engine.notifyChanged();
        });
    }

    private static void run(Context c, String token) throws Problem, Http, IOException, JSONException {
        SharedPreferences p = Store.prefs(c);
        String own = p.getString("sync_file", "");
        if (own.isEmpty()) {
            own = "pomodoro-boox-" + UUID.randomUUID().toString().substring(0, 6) + ".json";
            p.edit().putString("sync_file", own).commit();
        }
        String repo = findRepo(token);

        byte[] payload = new JSONObject().put("v", 1).put("device", "boox").put("tasks", Store.tasks(c))
                .put("tasks_updated", Store.tasksUpdated(c)).put("deleted", Store.ownDeleted(c))
                .put("sessions", Store.ownSessions(c))
                .put("log", Diag.tail(c, 80)).toString().getBytes(StandardCharsets.UTF_8);
        Map<String, String> files;
        for (int attempt = 0; ; attempt++) {
            files = listing(token, repo);
            if (blobSha(payload).equals(files.get(own))) break;
            JSONObject body = new JSONObject().put("message", "Lernzeiten aktualisiert (Boox)")
                    .put("content", Base64.encodeToString(payload, Base64.NO_WRAP));
            if (files.containsKey(own)) body.put("sha", files.get(own));
            try {
                call(token, "PUT", "/repos/" + repo + "/contents/" + own, body.toString(), false);
                break;
            } catch (Http e) {
                if (attempt > 0 || (e.code != 409 && e.code != 422)) throw e;
            }
        }

        JSONObject old = Store.remote(c), fresh = new JSONObject(), newest = null;
        for (Map.Entry<String, String> f : files.entrySet()) {
            if (f.getKey().equals(own)) continue;
            JSONObject known = old.optJSONObject(f.getKey());
            if (known == null || !f.getValue().equals(known.optString("sha"))) {
                JSONObject data = new JSONObject(text(call(token, "GET",
                        "/repos/" + repo + "/contents/" + f.getKey(), null, true)));
                data.getJSONArray("sessions");   // fehlt sie: Format unbekannt, alten Stand behalten
                known = new JSONObject().put("sha", f.getValue()).put("data", data);
            }
            fresh.put(f.getKey(), known);
            JSONObject data = known.getJSONObject("data");
            if (newest == null || data.optDouble("tasks_updated", 0) > newest.optDouble("tasks_updated", 0))
                newest = data;
        }
        if (!fresh.toString().equals(old.toString())) Store.write(c, "remote.json", fresh.toString());

        if (newest != null && newest.optDouble("tasks_updated", 0) > Store.tasksUpdated(c)) {
            JSONArray in = newest.optJSONArray("tasks"), good = new JSONArray();
            for (int i = 0; in != null && i < in.length(); i++) {
                JSONObject t = in.optJSONObject(i);
                if (t != null && !t.optString("id").isEmpty() && !t.optString("name").isEmpty()) good.put(t);
            }
            if (good.length() > 0) Store.setTasks(c, good, newest.optDouble("tasks_updated"));
        }
    }

    private static String findRepo(String token) throws Problem, Http, IOException, JSONException {
        String login = new JSONObject(text(call(token, "GET", "/user", null, false))).getString("login");
        String repo = login + "/" + REPO_NAME;
        try {
            // nie Lernzeiten in ein öffentliches Repo laden
            if (new JSONObject(text(call(token, "GET", "/repos/" + repo, null, false))).optBoolean("private"))
                return repo;
        } catch (Http e) {
            if (e.code != 404) throw e;
            throw new Problem("Das Repo „" + REPO_NAME + "“ gibt es nicht, oder der Schlüssel hat "
                    + "keinen Zugriff darauf.");
        }
        throw new Problem("Das Repo „" + REPO_NAME + "“ ist öffentlich. Bitte auf privat stellen.");
    }

    private static Map<String, String> listing(String token, String repo)
            throws Http, IOException, JSONException {
        Map<String, String> out = new TreeMap<>();
        try {
            JSONArray a = new JSONArray(text(call(token, "GET", "/repos/" + repo + "/contents/", null, false)));
            for (int i = 0; i < a.length(); i++) {
                String name = a.getJSONObject(i).getString("name");
                if (name.startsWith("pomodoro-") && name.endsWith(".json"))
                    out.put(name, a.getJSONObject(i).getString("sha"));
            }
        } catch (Http e) {
            if (e.code != 404) throw e;   // 404: Repo ist noch leer
        }
        return out;
    }

    private static byte[] call(String token, String method, String path, String body, boolean raw)
            throws Http, IOException {
        HttpURLConnection con = (HttpURLConnection) new URL(api + path).openConnection();
        try {
            con.setRequestMethod(method);
            con.setConnectTimeout(15_000);
            con.setReadTimeout(15_000);
            con.setUseCaches(false);
            con.setRequestProperty("Authorization", "Bearer " + token);
            con.setRequestProperty("Accept", raw ? "application/vnd.github.raw+json"
                    : "application/vnd.github+json");
            con.setRequestProperty("User-Agent", "pomodoro-sync");
            con.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            if (body != null) {
                con.setDoOutput(true);
                con.setRequestProperty("Content-Type", "application/json");
                con.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
            }
            int code = con.getResponseCode();
            if (code / 100 != 2) throw new Http(code);
            try (InputStream in = con.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                return out.toByteArray();
            }
        } finally {
            con.disconnect();
        }
    }

    private static String text(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }

    static String blobSha(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(("blob " + data.length + "\0").getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest(data)) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
