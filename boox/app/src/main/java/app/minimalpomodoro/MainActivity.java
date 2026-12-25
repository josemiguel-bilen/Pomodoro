package app.minimalpomodoro;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.function.Predicate;

/** Die App: Timer, Statistik, Einträge und Einstellungen auf vier Seiten. */
public final class MainActivity extends Activity {
    private static final String[][] TABS = {{"timer", "Timer"}, {"stats", "Statistik"},
            {"entries", "Einträge"}, {"settings", "Einstellungen"}};
    private static final int FILL = ViewGroup.LayoutParams.MATCH_PARENT;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable changed = this::onEngineChanged;
    private String tab = "timer";
    private String filter;               // Statistik: Aufgabe oder null = alle
    private int entryLimit = 30;
    private LocalDate newDay = LocalDate.now();
    private String newTask, newDuration = "";
    private LinearLayout page;
    private TextView syncStatus;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) tab = state.getString("tab", "timer");
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 1);
        build();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("tab", tab);
    }

    @Override
    protected void onStart() {
        super.onStart();
        TimerService.appVisible = true;
        Store.prefs(this).edit().putBoolean("hidden", false).commit();
        Engine.listen(changed);
        if (!Engine.finishIfDue(this)) Engine.apply(this);
        build();
        Sync.start(this);
    }

    @Override
    protected void onStop() {
        super.onStop();
        TimerService.appVisible = false;
        Engine.unlisten(changed);
        handler.removeCallbacksAndMessages(null);
        TimerService.update(this);
        Engine.notifyChanged();
    }

    private void onEngineChanged() {
        // Einträge und Einstellungen nicht neu aufbauen: dort könnte gerade getippt werden
        if (tab.equals("timer") || tab.equals("stats")) build();
        else if (syncStatus != null) syncStatus.setText(syncText());
    }

    // ------------------------------------------------------------- Gerüst --

    private void build() {
        handler.removeCallbacksAndMessages(null);
        syncStatus = null;
        LinearLayout root = column();
        root.setBackgroundColor(Color.WHITE);

        LinearLayout bar = Ui.row(this);
        for (String[] t : TABS) {
            boolean on = t[0].equals(tab);
            TextView b = Ui.fit(Ui.text(this, t[1], 17, on), 10, 17);
            b.setGravity(Gravity.CENTER);
            b.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
            if (on) b.setPaintFlags(b.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
            b.setOnClickListener(v -> show(t[0]));
            bar.addView(b, new LinearLayout.LayoutParams(0, Ui.dp(this, 56), t[1].length() + 4));
        }
        root.addView(bar);
        root.addView(line());

        page = column();
        int p = Ui.dp(this, narrow() ? 16 : 24);
        page.setPadding(p, p, p, p);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.addView(page);
        root.addView(scroll, new LinearLayout.LayoutParams(FILL, 0, 1));
        switch (tab) {
            case "stats": stats(); break;
            case "entries": entries(); break;
            case "settings": settings(); break;
            default: timer();
        }
        setContentView(root);
    }

    private void show(String t) {
        tab = t;
        build();
        if (!t.equals("timer")) Sync.start(this);
    }

    /** Schmales Fenster, z. B. im Split-Screen. */
    private boolean narrow() {
        return getResources().getConfiguration().screenWidthDp < 520;
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        build();
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private View line() {
        View v = new View(this);
        v.setBackgroundColor(Color.BLACK);
        v.setLayoutParams(new LinearLayout.LayoutParams(FILL, Ui.dp(this, 1)));
        return v;
    }

    private void add(View v, float top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(FILL, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, top);
        page.addView(v, p);
    }

    private void addWrapped(View v, float top) {
        page.addView(v, Ui.wrap(this, 0, top));
    }

    private void heading(String s) {
        add(Ui.text(this, s, 20, true), page.getChildCount() == 0 ? 0 : 32);
    }

    private void note(String s) {
        add(Ui.text(this, s, 15, false), 6);
    }

    private TextView button(String s, boolean primary, Runnable r) {
        return Ui.button(this, s, 17, primary, false, r);
    }

    private EditText input(String value, int type, Predicate<String> onChange) {
        EditText e = new EditText(this);
        e.setInputType(type);
        e.setText(value);
        e.setTextSize(18);
        e.setTextColor(Color.BLACK);
        e.setSingleLine(true);
        e.setBackground(Ui.box(this, Color.WHITE, Color.BLACK, 6));
        int p = Ui.dp(this, 10);
        e.setPadding(p, p, p, p);
        if (onChange != null) e.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                e.setError(onChange.test(s.toString().trim()) ? null : "Bitte prüfen");
            }
        });
        return e;
    }

    private void open(Intent i) {
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            message("Das geht auf diesem Gerät nicht von hier aus. Bitte direkt in den Android-Einstellungen öffnen.");
        }
    }

    private void message(String s) {
        new AlertDialog.Builder(this).setMessage(s).setPositiveButton("OK", null).show();
    }

    private interface TaskPick { void pick(String id); }

    private void chooseTask(TaskPick onPick) {
        JSONArray a = Store.tasks(this);
        String[] names = new String[a.length()];
        for (int i = 0; i < names.length; i++) names[i] = a.optJSONObject(i).optString("name");
        new AlertDialog.Builder(this).setTitle("Aufgabe")
                .setItems(names, (d, i) -> onPick.pick(a.optJSONObject(i).optString("id"))).show();
    }

    // -------------------------------------------------------------- Timer --

    private void timer() {
        page.setGravity(Gravity.CENTER_HORIZONTAL);
        String phase = Engine.phase(this);
        boolean timing = Engine.timing(this), running = Engine.running(this);

        if (!TimerService.canFloat(this) && Store.prefs(this).getBoolean("overlay", true)) {
            note("Damit der Timer als kleines Fenster über Anki bleibt, braucht er einmal die Erlaubnis "
                    + "„Über anderen Apps anzeigen“.");
            addWrapped(button("Erlauben", true, this::askOverlay), 10);
        }

        if (Store.prefs(this).getBoolean("force_stopped", false) && !KeepAlive.allowed(this)) offerProtection();

        View space = new View(this);
        page.addView(space, new LinearLayout.LayoutParams(1, 0, 1));

        if (phase.equals("focus")) {
            addWrapped(Ui.text(this, Store.taskName(this, Store.prefs(this).getString("focus_task", "")), 22, false), 0);
        } else if (phase.equals("break")) {
            addWrapped(Ui.text(this, "Break", 22, false), 0);
        } else {
            addWrapped(button(Store.taskName(this, Store.activeTask(this)) + "  ▾", false, () -> chooseTask(id -> {
                Store.prefs(this).edit().putString("task", id).commit();
                Engine.notifyChanged();
            })), 0);
        }

        long left = timing ? Stats.minutesLeft(Engine.remaining(this)) : 0;
        String big = timing ? left + " min" : phase.equals("choice") ? "Fertig" : phase.equals("pick") ? "Break"
                : Ui.num(Store.minutes(this, "focus")) + " min";
        boolean low = getResources().getConfiguration().screenHeightDp < 560;
        TextView time = Ui.fit(Ui.text(this, big, 88, false), 40, low ? 60 : 96);
        time.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(FILL, Ui.dp(this, low ? 84 : 130));
        tp.topMargin = Ui.dp(this, low ? 4 : 16);
        page.addView(time, tp);
        String under = !timing ? "" : !running ? "pausiert"
                : "bis " + DateFormat.getTimeFormat(this).format(new Date(Engine.end(this)));
        addWrapped(Ui.text(this, under, 20, false), 4);

        LinearLayout row = Ui.row(this);
        switch (phase) {
            case "idle": action(row, "Start", "start", true); break;
            case "choice":
                action(row, "Start", "start", true);
                action(row, "Break", "break", false);
                break;
            case "pick":
                boolean due = Engine.longDue(this);
                action(row, "Short " + Ui.num(Store.minutes(this, "short")), "short", !due);
                action(row, "Long " + Ui.num(Store.minutes(this, "long")), "long", due);
                action(row, "←", "back", false);
                break;
            default:
                action(row, running ? "Pause" : "Weiter", running ? "pause" : "resume", !running);
                action(row, phase.equals("focus") ? "Stop" : "Skip", phase.equals("focus") ? "stop" : "skip", false);
        }
        addWrapped(row, low ? 12 : 28);

        page.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        addWrapped(Ui.text(this, "heute " + Stats.hm(Engine.todayMinutes(this)), 20, true), 24);

        if (timing && running) handler.postDelayed(() -> {
            if (!Engine.finishIfDue(this)) build();
        }, Stats.untilNextMinute(Engine.remaining(this)) + 50);
    }

    private void action(LinearLayout row, String text, String act, boolean primary) {
        row.addView(Ui.button(this, text, narrow() ? 20 : 26, primary, false, () -> Engine.act(this, act)),
                Ui.wrap(this, row.getChildCount() == 0 ? 0 : narrow() ? 8 : 16, 0));
    }

    // ---------------------------------------------------------- Statistik --

    private void stats() {
        List<Entry> all = Store.entries(this);
        LocalDate today = LocalDate.now();
        JSONArray tasks = Store.tasks(this);

        LinearLayout chips = Ui.row(this);
        chip(chips, null, "Alle");
        for (int i = 0; i < tasks.length(); i++)
            chip(chips, tasks.optJSONObject(i).optString("id"), tasks.optJSONObject(i).optString("name"));
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(chips);
        add(scroll, 0);

        TreeMap<LocalDate, Double> days = Stats.daily(all, filter);
        int[] streak = Stats.streaks(days, today);
        String[][] cells = {
                {Stats.hm(Stats.day(days, today)), "heute"},
                {Stats.hm(Stats.week(days, today)), "diese Woche"},
                {streak[0] + (streak[0] == 1 ? " Tag Streak" : " Tage Streak"), "Rekord " + streak[1]},
                {Stats.hm(Stats.average(days, today, 30)), "Ø pro Tag"},
                {Stats.hm(Stats.average(days, today, 56) * 7), "Ø pro Woche"},
                {Integer.toString(days.size()), "aktive Tage"}};
        int cols = narrow() ? 2 : 3;
        for (int r = 0; r < cells.length / cols; r++) {
            LinearLayout row = Ui.row(this);
            for (int k = r * cols; k < (r + 1) * cols; k++) {
                LinearLayout cell = column();
                cell.addView(Ui.text(this, cells[k][0], narrow() ? 22 : 26, true));
                cell.addView(Ui.text(this, cells[k][1], 14, false));
                row.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
            add(row, 24);
        }

        heading("Letzte 14 Tage");
        page.addView(new BarView(this, days), new LinearLayout.LayoutParams(FILL, Ui.dp(this, 200)));

        heading("Pro Aufgabe");
        tableRow(true, "", "heute", "Woche", "Ø/Wo.", "Ziel");
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject t = tasks.optJSONObject(i);
            TreeMap<LocalDate, Double> d = Stats.daily(all, t.optString("id"));
            double goal = t.optDouble("goal", 0) * 60, done = Stats.day(d, today);
            tableRow(false, t.optString("name"), Stats.hm(done), Stats.hm(Stats.week(d, today)),
                    Stats.hm(Stats.average(d, today, 56) * 7),
                    goal > 0 ? Math.round(done / goal * 100) + " % von " + Ui.num(goal / 60) + "h" : "–");
        }
        if (Sync.connected(this)) {
            TextView s = Ui.text(this, syncText(), 14, false);
            add(s, 28);
        }
    }

    private void chip(LinearLayout row, String id, String name) {
        boolean on = id == null ? filter == null : id.equals(filter);
        row.addView(button(name, on, () -> {
            filter = id;
            build();
        }), Ui.wrap(this, row.getChildCount() == 0 ? 0 : 8, 0));
    }

    private void tableRow(boolean head, String... cells) {
        LinearLayout row = Ui.row(this);
        for (int i = 0; i < cells.length; i++) {
            TextView t = Ui.text(this, cells[i], head || narrow() ? 14 : 17, !head && i == 0);
            t.setPadding(0, 0, Ui.dp(this, 8), 0);
            row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT,
                    i == 0 || i == cells.length - 1 ? 1.5f : 1));
        }
        add(row, 8);
    }

    // ----------------------------------------------------------- Einträge --

    private void entries() {
        heading("Zeit nachtragen");
        note("Dauer in Minuten (90), als h:mm (1:30) oder mit h (1,5h). Mit Minus (-30) ziehst du Zeit ab.");
        if (newTask == null) newTask = Store.activeTask(this);
        LinearLayout row = Ui.row(this);
        LocalDate today = LocalDate.now();
        String day = newDay.equals(today) ? "heute" : newDay.equals(today.minusDays(1)) ? "gestern"
                : newDay.format(DateTimeFormatter.ofPattern("dd.MM.yyyy"));
        EditText dur = input(newDuration, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, s -> {
            newDuration = s;
            return true;
        });
        dur.setHint("Dauer");
        row.addView(button(day, false, () -> {
            DatePickerDialog d = new DatePickerDialog(this, (v, y, m, dd) -> {
                newDay = LocalDate.of(y, m + 1, dd);
                build();
            }, newDay.getYear(), newDay.getMonthValue() - 1, newDay.getDayOfMonth());
            d.getDatePicker().setMaxDate(System.currentTimeMillis());
            d.show();
        }));
        row.addView(button(Store.taskName(this, newTask) + "  ▾", false, () -> chooseTask(id -> {
            newTask = id;
            build();
        })), Ui.wrap(this, 10, 0));
        add(row, 12);
        LinearLayout row2 = Ui.row(this);
        row2.addView(dur, new LinearLayout.LayoutParams(Ui.dp(this, 140), ViewGroup.LayoutParams.WRAP_CONTENT));
        row2.addView(button("Hinzufügen", true, () -> {
            double min;
            try {
                min = Stats.duration(dur.getText().toString());
            } catch (NumberFormatException e) {
                dur.setError("z. B. 90, 1:30 oder 1,5h");
                return;
            }
            LocalDateTime start = newDay.atTime(12, 0);
            Store.addSession(this, start, start.plusMinutes((long) Math.max(0, min)), min, newTask, true, true);
            newDuration = "";
            Sync.start(this);
            build();
        }), Ui.wrap(this, 10, 0));
        add(row2, 10);

        heading("Letzte Einträge");
        List<Entry> all = Store.entries(this);
        all.sort(Comparator.comparing((Entry e) -> e.start).reversed());
        if (all.isEmpty()) note("Noch keine Einträge.");
        DateTimeFormatter dm = DateTimeFormatter.ofPattern("dd.MM. HH:mm");
        for (Entry e : all.subList(0, Math.min(entryLimit, all.size()))) {
            LinearLayout r = Ui.row(this);
            String wd = e.start.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.GERMAN).substring(0, 2);
            String[] c = {wd + " " + e.start.format(dm), Store.taskName(this, e.task), Stats.hm(e.min),
                    e.kind + (e.device == null ? "" : " · " + e.device)};
            float[] w = {1.5f, 1.3f, 1, 1.7f};
            for (int i = 0; i < c.length; i++)
                r.addView(Ui.text(this, c[i], narrow() ? 14 : 16, i == 2),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w[i]));
            TextView x = Ui.text(this, "✕", 18, false);
            x.setGravity(Gravity.CENTER);
            x.setMinWidth(Ui.dp(this, 48));
            x.setMinHeight(Ui.dp(this, 44));
            x.setContentDescription("Eintrag löschen");
            x.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setMessage("Eintrag löschen?\n" + String.join("  ·  ", c[0], c[1], c[2]))
                    .setPositiveButton("Löschen", (d, i) -> {
                        Store.delete(this, e);
                        Sync.start(this);
                        build();
                    }).setNegativeButton("Abbrechen", null).show());
            r.addView(x);
            add(r, 0);
        }
        if (all.size() > entryLimit)
            addWrapped(button("Ältere anzeigen", false, () -> {
                entryLimit += 50;
                build();
            }), 12);
    }

    // ------------------------------------------------------ Einstellungen --

    private void settings() {
        SharedPreferences p = Store.prefs(this);
        heading("Dauer in Minuten");
        LinearLayout row = Ui.row(this);
        String[][] fields = {{"focus", "Pomodoro"}, {"short", "Short"}, {"long", "Long"}};
        for (String[] f : fields)
            field(row, f[1], Ui.num(Store.minutes(this, f[0])), s -> {
                try {
                    float v = Float.parseFloat(s.replace(',', '.'));
                    if (!(v > 0 && v <= 1440)) return false;
                    p.edit().putFloat(f[0], v).commit();
                    return true;
                } catch (NumberFormatException e) {
                    return false;
                }
            });
        field(row, "Long nach", Integer.toString(p.getInt("long_every", 4)), s -> {
            try {
                int v = Integer.parseInt(s);
                if (v < 0 || v > 20) return false;
                p.edit().putInt("long_every", v).commit();
                return true;
            } catch (NumberFormatException e) {
                return false;
            }
        });
        add(row, 8);
        note("Long Break vorschlagen nach so vielen Pomodoros, 0 = nie.");

        heading("Signal und Fenster");
        LinearLayout tone = Ui.row(this);
        tone.addView(check("Ton am Ende", p.getBoolean("sound", true),
                on -> p.edit().putBoolean("sound", on).commit()));
        tone.addView(button("Testen", false, () -> Chime.play(this, true)), Ui.wrap(this, 20, 0));
        add(tone, 8);
        add(check("Kleines Fenster über anderen Apps", p.getBoolean("overlay", true),
                on -> p.edit().putBoolean("overlay", on).commit()), 8);
        if (!TimerService.canFloat(this))
            addWrapped(button("Fenster erlauben", true, this::askOverlay), 8);
        if (!getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName())) {
            note("Damit das Signal pünktlich kommt, sollte Android die App nicht schlafen legen.");
            addWrapped(button("Energiesparen ausschalten", false, () -> open(
                    new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:" + getPackageName())))), 8);
        }
        if (KeepAlive.allowed(this)) {
            note("Schutz vor dem Aufräumen ist an: Stoppt das Boox die App, kommt sie von selbst zurück.");
        } else {
            offerProtection();
        }
        note("Boox: Zusätzlich hilft es, Pomodoro in den Freeze-Einstellungen auszuschalten.");

        heading("Aufgaben");
        JSONArray tasks = Store.tasks(this);
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject t = tasks.optJSONObject(i);
            int index = i;
            double goal = t.optDouble("goal", 0);
            addWrapped(button(t.optString("name") + (goal > 0 ? "  ·  Ziel " + Ui.num(goal) + " h/Tag" : ""),
                    false, () -> editTask(index)), 8);
        }
        addWrapped(button("+ Aufgabe", false, () -> editTask(-1)), 8);

        heading("Abgleich mit dem Laptop");
        if (Sync.connected(this)) {
            syncStatus = Ui.text(this, syncText(), 17, false);
            add(syncStatus, 8);
            LinearLayout r = Ui.row(this);
            r.addView(button("Jetzt abgleichen", true, () -> Sync.start(this)));
            r.addView(button("Trennen", false, () -> {
                p.edit().remove("token").remove("sync_error").commit();
                build();
            }), Ui.wrap(this, 10, 0));
            add(r, 12);
        } else {
            note("Über ein privates Repo in deinem GitHub-Konto. Ohne Verbindung zählt jedes Gerät für sich.");
            note("1. Privates Repo „" + Sync.REPO_NAME + "“ anlegen (nur einmal, gilt für beide Geräte).");
            addWrapped(button("Repo anlegen", false, () -> open(
                    new Intent(Intent.ACTION_VIEW, Uri.parse(Sync.NEW_REPO_URL)))), 8);
            note("2. Schlüssel erstellen: bei „Repository access“ „Only select repositories“ und „"
                    + Sync.REPO_NAME + "“ wählen, unten erstellen und kopieren.");
            addWrapped(button("Schlüssel erstellen", false, () -> open(
                    new Intent(Intent.ACTION_VIEW, Uri.parse(Sync.NEW_TOKEN_URL)))), 8);
            note("3. Schlüssel hier einfügen.");
            EditText e = input("", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, null);
            add(e, 8);
            addWrapped(button("Verbinden", true, () -> {
                String token = e.getText().toString().trim();
                if (token.isEmpty()) return;
                p.edit().putString("token", token).remove("sync_error").remove("sync_last").commit();
                Sync.start(this);
                build();
            }), 10);
        }
        protocol();
    }

    private void protocol() {
        heading("Protokoll");
        note("Für die Fehlersuche: wann die App lief und warum Android sie beendet hat. "
                + "Mit Sync landet es auch auf dem Laptop.");
        String log = Diag.tail(this, 25);
        TextView t = Ui.text(this, log.isEmpty() ? "Noch leer." : log, 13, false);
        t.setTypeface(android.graphics.Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        add(t, 8);
    }

    private void field(LinearLayout row, String label, String value, Predicate<String> onChange) {
        LinearLayout box = column();
        box.addView(Ui.text(this, label, 14, false));
        box.addView(input(value, InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL, onChange),
                new LinearLayout.LayoutParams(FILL, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        if (row.getChildCount() > 0) lp.leftMargin = Ui.dp(this, 12);
        row.addView(box, lp);
    }

    private interface Toggle { void set(boolean on); }

    private CheckBox check(String text, boolean on, Toggle t) {
        CheckBox b = new CheckBox(this);
        b.setText(text);
        b.setTextSize(17);
        b.setTextColor(Color.BLACK);
        b.setMinHeight(Ui.dp(this, 48));
        b.setChecked(on);
        b.setOnCheckedChangeListener((v, x) -> t.set(x));
        return b;
    }

    private void offerProtection() {
        note("Dein Gerät stoppt Apps im Hintergrund, dann fehlen Fenster und Signal. Mit "
                + "„Benachrichtigungszugriff“ startet Android Pomodoro danach von selbst neu. "
                + "Pomodoro liest keine Benachrichtigungen, es braucht nur diese Verbindung."
                + (Build.VERSION.SDK_INT >= 33 ? " Ist der Schalter grau: App-Info → ⋮ → "
                + "„Eingeschränkte Einstellungen zulassen“." : ""));
        addWrapped(button("Schutz einschalten", true, this::askProtection), 10);
    }

    private void askProtection() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                                KeepAlive.name(this).flattenToString()));
                return;
            } catch (ActivityNotFoundException e) {
                // dann die Liste aller Apps
            }
        }
        open(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
    }

    private void askOverlay() {
        open(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
    }

    private void editTask(int index) {
        JSONArray tasks = Store.tasks(this);
        JSONObject t = index < 0 ? new JSONObject() : tasks.optJSONObject(index);
        EditText name = input(t.optString("name"), InputType.TYPE_CLASS_TEXT, null);
        name.setHint("Name");
        double old = t.optDouble("goal", 0);
        EditText goal = input(old > 0 ? Ui.num(old) : "",
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL, null);
        goal.setHint("Ziel in Stunden pro Tag (optional)");
        LinearLayout box = column();
        int p = Ui.dp(this, 20);
        box.setPadding(p, p, p, 0);
        box.addView(name);
        box.addView(goal, Ui.wrap(this, 0, 10));
        goal.getLayoutParams().width = FILL;
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(index < 0 ? "Neue Aufgabe" : "Aufgabe bearbeiten").setView(box)
                .setPositiveButton("Speichern", (d, w) -> {
                    String n = name.getText().toString().trim();
                    if (n.isEmpty()) return;
                    double g = 0;
                    try {
                        g = Math.max(0, Math.min(24, Double.parseDouble(goal.getText().toString().replace(',', '.'))));
                    } catch (NumberFormatException e) {
                        // leer = kein Ziel
                    }
                    try {
                        t.put("name", n).put("goal", g);
                        if (index < 0) tasks.put(t.put("id", "t" + System.currentTimeMillis() / 1000));
                    } catch (JSONException e) {
                        throw new IllegalStateException(e);
                    }
                    saveTasks(tasks);
                }).setNegativeButton("Abbrechen", null);
        if (index >= 0 && tasks.length() > 1) b.setNeutralButton("Löschen", (d, w) -> {
            tasks.remove(index);
            saveTasks(tasks);
        });
        b.show();
    }

    private void saveTasks(JSONArray tasks) {
        Store.editTasks(this, tasks);
        Sync.start(this);
        build();
    }

    private String syncText() {
        if (Sync.busy) return "Gleicht gerade ab …";
        SharedPreferences p = Store.prefs(this);
        String error = p.getString("sync_error", "");
        if (!error.isEmpty()) return error;
        long last = p.getLong("sync_last", 0);
        if (last == 0) return "Verbunden";
        int others = Store.remote(this).length();
        return "Zuletzt abgeglichen: " + DateFormat.format("dd.MM. HH:mm", last) + " · "
                + (others == 0 ? "noch kein anderes Gerät" : others == 1 ? "1 anderes Gerät" : others + " andere Geräte");
    }
}
