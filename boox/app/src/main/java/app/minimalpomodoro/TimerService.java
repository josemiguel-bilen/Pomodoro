package app.minimalpomodoro;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Date;

/** Hält den Timer im Hintergrund wach und zeigt das schwebende Fenster über anderen Apps. */
public final class TimerService extends Service {
    static boolean appVisible;   // dann steht alles schon in der App, das Fenster wäre doppelt
    private static TimerService instance;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresh = this::refresh;
    private WindowManager wm;
    private WindowManager.LayoutParams params;
    private LinearLayout window;
    private String shown = "";

    /** Entfernt das System das Fenster (statt uns), kurz danach neu zeigen. */
    private final View.OnAttachStateChangeListener lost = new View.OnAttachStateChangeListener() {
        @Override
        public void onViewAttachedToWindow(View v) {}

        @Override
        public void onViewDetachedFromWindow(View v) {
            if (v != window) return;
            Diag.log(TimerService.this, "Fenster vom System entfernt, wird neu gezeigt");
            window = null;
            shown = "";
            handler.postDelayed(refresh, 1500);
        }
    };

    /** Geht nach dem Aufwachen des Geräts sofort auf den richtigen Stand. */
    private final BroadcastReceiver wake = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            refresh();
        }
    };

    /** Für den Test-Build: Das Fenster ist für Testwerkzeuge sonst unsichtbar. */
    static LinearLayout currentWindow() {
        return instance == null ? null : instance.window;
    }

    static boolean canFloat(Context c) {
        return Settings.canDrawOverlays(c);
    }

    private static boolean windowWanted(Context c) {
        return !appVisible && canFloat(c) && Store.prefs(c).getBoolean("overlay", true)
                && !Store.prefs(c).getBoolean("hidden", false);
    }

    private static boolean wanted(Context c) {
        return windowWanted(c) || !Engine.phase(c).equals("idle");
    }

    /** Vom Wächter-Wecker: läuft der Dienst noch und steht das Fenster? */
    static void check(Context c) {
        if (instance != null) {
            instance.refresh();
        } else if (wanted(c)) {
            Diag.log(c, "Wächter: Dienst fehlte, wird neu gestartet");
            update(c);
        }
    }

    /** Dienst starten, falls er gebraucht wird; ein laufender passt sich über refresh() an. */
    static void update(Context c) {
        if (instance != null || !wanted(c)) return;
        try {
            c.startForegroundService(new Intent(c, TimerService.class));
        } catch (RuntimeException e) {   // aus dem Hintergrund evtl. verboten; der Wecker läuft trotzdem
            Diag.log(c, "Dienst nicht gestartet: " + e);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        wm = getSystemService(WindowManager.class);
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("timer", "Laufender Timer", NotificationManager.IMPORTANCE_LOW));
        registerReceiver(wake, new IntentFilter(Intent.ACTION_SCREEN_ON));
        Engine.listen(refresh);
        Diag.log(this, "Dienst gestartet");
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        instance = this;
        startForeground(1, notification());
        refresh();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        Diag.log(this, "Dienst beendet" + (Engine.phase(this).equals("idle") ? "" : " (Phase " + Engine.phase(this) + ")"));
        if (instance == this) instance = null;
        Engine.unlisten(refresh);
        unregisterReceiver(wake);
        handler.removeCallbacksAndMessages(null);
        removeWindow();
        super.onDestroy();
    }

    @Override
    public void onTaskRemoved(Intent root) {
        Diag.log(this, "App aus der Übersicht entfernt");
        super.onTaskRemoved(root);
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    private void refresh() {
        handler.removeCallbacks(refresh);
        if (Engine.finishIfDue(this)) return;   // meldet sich über den Listener gleich wieder
        if (!wanted(this)) {
            instance = null;
            removeWindow();
            watch(false);
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        getSystemService(NotificationManager.class).notify(1, notification());
        if (windowWanted(this)) showWindow();
        else removeWindow();
        watch(true);
        if (Engine.timing(this) && Engine.running(this))
            handler.postDelayed(refresh, Stats.untilNextMinute(Engine.remaining(this)) + 50);
    }

    /**
     * Wächter-Wecker: Beendet das System den Prozess (z. B. bei wenig Speicher), startet er Dienst
     * und Fenster neu. „Stopp erzwingen“ löscht auch ihn, dafür gibt es KeepAlive. Solange alles läuft, wird er jede Minute weiter nach hinten geschoben
     * und klingelt nie. Weckt das Gerät nicht auf, kommt aber sofort, wenn es wieder an ist.
     */
    private void watch(boolean on) {
        AlarmManager am = getSystemService(AlarmManager.class);
        PendingIntent pi = PendingIntent.getBroadcast(this, 4, new Intent(this, WatchdogReceiver.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        if (!on) {
            am.cancel(pi);
            return;
        }
        long at = SystemClock.elapsedRealtime() + (Engine.timing(this) && Engine.running(this) ? 75_000 : 300_000);
        try {
            am.setExact(AlarmManager.ELAPSED_REALTIME, at, pi);
        } catch (SecurityException e) {
            am.set(AlarmManager.ELAPSED_REALTIME, at, pi);
        }
    }

    private Notification notification() {
        String phase = Engine.phase(this), text;
        if (Engine.timing(this)) {
            text = (phase.equals("focus") ? Store.taskName(this, Store.prefs(this).getString("focus_task", ""))
                    : "Break") + (Engine.running(this)
                    ? " bis " + DateFormat.getTimeFormat(this).format(new Date(Engine.end(this)))
                    : " · pausiert, noch " + Stats.minutesLeft(Engine.remaining(this)) + " min");
        } else {
            text = phase.equals("idle") ? "Bereit" : "Pomodoro fertig: Start oder Break?";
        }
        return new Notification.Builder(this, "timer").setSmallIcon(R.drawable.ic_note)
                .setContentTitle(text).setOngoing(true).setShowWhen(false)
                .setContentIntent(PendingIntent.getActivity(this, 3, new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_IMMUTABLE)).build();
    }

    // ------------------------------------------------- Schwebendes Fenster --

    private void showWindow() {
        String phase = Engine.phase(this);
        boolean running = Engine.running(this), done = phase.equals("choice");
        String label;
        if (Engine.timing(this)) {
            label = (phase.equals("break") ? "Break " : "") + Stats.minutesLeft(Engine.remaining(this)) + " min";
        } else {
            label = done ? "Fertig" : phase.equals("pick") ? "Break" : Store.taskName(this, Store.activeTask(this));
        }
        // Nur neu zeichnen, wenn sich wirklich etwas ändert (E-Ink flackert sonst)
        String key = phase + running + label + Store.minutes(this, "short") + Store.minutes(this, "long");
        if (window != null && key.equals(shown)) return;
        shown = key;

        boolean create = window == null;
        if (create) {
            window = new LinearLayout(this);
            window.setGravity(Gravity.CENTER_VERTICAL);
            int p = Ui.dp(this, 6);
            window.setPadding(p, p, p, p);
        }
        window.removeAllViews();
        // Nach dem Pomodoro schwarz: auch ohne Ton nicht zu übersehen
        window.setBackground(Ui.box(this, done ? Color.BLACK : Color.WHITE, Color.BLACK, 12));
        TextView t = Ui.text(this, label, 20, true);
        t.setTextColor(done ? Color.WHITE : Color.BLACK);
        t.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        t.setMaxWidth(Ui.dp(this, 180));
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setOnTouchListener(new Drag());
        window.addView(t);
        switch (phase) {
            case "idle": add("Start", "start", true, false); break;
            case "choice":
                add("Start", "start", true, true);
                add("Break", "break", false, true);
                break;
            case "pick":
                boolean due = Engine.longDue(this);
                add("Short " + Ui.num(Store.minutes(this, "short")), "short", !due, false);
                add("Long " + Ui.num(Store.minutes(this, "long")), "long", due, false);
                break;
            default:
                add(running ? "Pause" : "Weiter", running ? "pause" : "resume", false, false);
                if (phase.equals("break")) add("Skip", "skip", false, false);
                else if (!running) add("Stop", "stop", false, false);
        }
        TextView x = Ui.text(this, "×", 22, true);
        x.setContentDescription("Fenster ausblenden");
        x.setTextColor(done ? Color.WHITE : Color.BLACK);
        x.setGravity(Gravity.CENTER);
        x.setMinWidth(Ui.dp(this, 44));
        x.setMinHeight(Ui.dp(this, 48));
        x.setOnClickListener(v -> {   // kommt am Ende des Pomodoros oder nach Öffnen der App wieder
            Store.prefs(this).edit().putBoolean("hidden", true).commit();
            refresh();
        });
        window.addView(x);

        if (!create) return;
        params = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.END;
        params.x = Store.prefs(this).getInt("win_x", Ui.dp(this, 16));
        params.y = Store.prefs(this).getInt("win_y", Ui.dp(this, 72));
        params.windowAnimations = 0;
        params.setTitle("PomodoroWindow");
        try {
            wm.addView(window, params);
            window.addOnAttachStateChangeListener(lost);
        } catch (RuntimeException e) {   // Erlaubnis gerade entzogen
            Diag.log(this, "Fenster nicht gezeigt: " + e);
            window = null;
        }
    }

    private void add(String text, String action, boolean primary, boolean inverse) {
        window.addView(Ui.button(this, text, 18, primary, inverse, () -> Engine.act(this, action)),
                Ui.wrap(this, 6, 0));
    }

    private void removeWindow() {
        LinearLayout w = window;
        window = null;
        if (w == null) return;
        w.removeOnAttachStateChangeListener(lost);
        try {
            wm.removeView(w);
        } catch (RuntimeException e) {   // war schon weg
            Log.w("Pomodoro", "Fenster", e);
        }
    }

    /** Am Text ziehen verschiebt das Fenster, Antippen öffnet die App. */
    private final class Drag implements View.OnTouchListener {
        private float x0, y0;
        private int px, py;
        private boolean moved;

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    x0 = e.getRawX();
                    y0 = e.getRawY();
                    px = params.x;
                    py = params.y;
                    moved = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - x0, dy = e.getRawY() - y0;
                    if (!moved && Math.hypot(dx, dy) < Ui.dp(TimerService.this, 10)) break;
                    moved = true;
                    Point size = new Point();
                    wm.getDefaultDisplay().getRealSize(size);
                    params.x = clamp(px - Math.round(dx), size.x - window.getWidth());
                    params.y = clamp(py + Math.round(dy), size.y - window.getHeight());
                    wm.updateViewLayout(window, params);
                    break;
                case MotionEvent.ACTION_UP:
                    if (moved) {
                        Store.prefs(TimerService.this).edit().putInt("win_x", params.x)
                                .putInt("win_y", params.y).apply();
                    } else {
                        v.performClick();
                        startActivity(new Intent(TimerService.this, MainActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    }
                    break;
                default:
            }
            return true;
        }

        private int clamp(int v, int max) {
            return Math.max(0, Math.min(v, Math.max(0, max)));
        }
    }
}
