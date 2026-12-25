"""Durchlauf auf einem Android-Emulator, im Format eines Boox 10.3 (läuft in GitHub Actions).

    python3 boox/e2e.py app-debug.apk ausgabeordner

Prüft Timer, schwebendes Fenster, Wecker im Tiefschlaf und den Sync mit dem echten
Laptop-Code (pomodoro_sync.py) über den Testserver tests/fake_github.py.
"""

import json
import re
import subprocess
import sys
import tempfile
import threading
import time
import xml.etree.ElementTree as ET
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path[:0] = [str(ROOT), str(ROOT / "tests")]
import fake_github  # noqa: E402
import pomodoro_sync as sync  # noqa: E402

PKG = "app.minimalpomodoro"
APK, OUT = sys.argv[1], Path(sys.argv[2])
OUT.mkdir(parents=True, exist_ok=True)
failed = []


def adb(*args, binary=False, check=False):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=180)
    if check and r.returncode:
        raise RuntimeError(f"adb {args}: {r.stderr.decode()} {r.stdout.decode()}")
    return r.stdout if binary else r.stdout.decode(errors="replace")


def sh(cmd):
    return adb("shell", cmd)


def shot(name):
    (OUT / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))


def check(name, ok, info=""):
    print(("OK      " if ok else "FEHLER  ") + name, info if not ok else "", flush=True)
    if not ok:
        failed.append(name)
        shot("fehler-" + re.sub(r"\W+", "-", name))


def wait(cond, seconds=15):
    end = time.time() + seconds
    while time.time() < end:
        v = cond()
        if v:
            return v
        time.sleep(0.4)
    return cond()


def prefs():
    xml = sh(f"run-as {PKG} cat shared_prefs/pomodoro.xml")
    try:
        return {e.get("name"): e.get("value") if e.get("value") is not None else e.text
                for e in ET.fromstring(xml.strip())}
    except ET.ParseError:
        return {}


def data(name):
    try:
        return json.loads(sh(f"run-as {PKG} cat files/{name}"))
    except ValueError:
        return None


def nodes():
    """Alle sichtbaren Texte mit Mittelpunkt, auch aus dem schwebenden Fenster."""
    for flags in ("--windows", ""):
        sh("rm -f /sdcard/ui.xml")
        sh(f"uiautomator dump {flags} /sdcard/ui.xml")
        xml = sh("cat /sdcard/ui.xml")
        if "<" in xml:
            break
    out = []
    try:
        tree = ET.fromstring(xml[xml.index("<"):].strip())
    except (ValueError, ET.ParseError):
        return out
    for n in tree.iter():
        m = re.findall(r"\d+", n.get("bounds") or "")
        if len(m) == 4:
            x0, y0, x1, y1 = map(int, m)
            out.append((n.get("text") or "", n.get("content-desc") or "", (x0 + x1) // 2,
                        (y0 + y1) // 2, n.get("package")))
    return out


def find(text, pkg=PKG):
    if window():   # in das schwebende Fenster kann uiautomator nicht hineinsehen
        sh(f"am broadcast -n {PKG}/.DebugReceiver")
        for n in data("window.json") or []:
            if text in n[:2]:
                return (*n, PKG)
    return next((n for n in nodes() if text in (n[0], n[1]) and n[4] == pkg), None)


def clear_dialogs():
    """Hängende Google-Dienste im Emulator öffnen ab und zu einen ANR-Dialog über allem."""
    if "Not Responding" not in sh("dumpsys window windows"):
        return
    n = next((n for n in nodes() if n[0] in ("Wait", "Close app")), None)
    if n:
        print("ANR-Dialog geschlossen", flush=True)
        sh(f"input tap {n[2]} {n[3]}")
        time.sleep(1)


def tap(text):
    clear_dialogs()
    n = wait(lambda: find(text), 12)
    if not n:
        check(f"Element '{text}' gefunden", False, [x[0] for x in nodes() if x[0]][:40])
        return
    sh(f"input tap {n[2]} {n[3]}")
    time.sleep(0.8)


def config(**kw):
    args = " ".join(f"--ef {k} {v}" if isinstance(v, float) else f"--es {k} {v}" for k, v in kw.items())
    sh(f"am broadcast -n {PKG}/.DebugReceiver {args}")


def launch():
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(1)


def other_app():
    sh("am start -W -a android.intent.action.DIAL")   # die Einstellungen blenden fremde Fenster aus
    time.sleep(1.5)


def window():
    # nur echte Fenstereinträge; Android 12 nennt entfernte Fenster noch eine Weile anderswo
    return re.search(r"Window #\d+ Window\{\w+ u\d+ PomodoroWindow\}", sh("dumpsys window windows")) is not None


def phase():
    return prefs().get("phase", "idle")


adb("wait-for-device")
wait(lambda: sh("getprop sys.boot_completed").strip() == "1", 120)
print("Android", sh("getprop ro.build.version.release").strip(), flush=True)
sh("wm size 1860x2480")
sh("wm density 300")
time.sleep(3)
print(sh("wm size"), sh("wm density"), flush=True)
for k in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
    sh(f"settings put global {k} 0")
adb("install", "-r", APK, check=True)
sh(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")   # gibt es erst ab Android 13
adb("logcat", "-c")

# --- Erster Start ohne Fenster-Erlaubnis
launch()
check("Hinweis auf Fenster-Erlaubnis", wait(lambda: find("Erlauben")))
shot("01-erster-start")
sh(f"appops set {PKG} SYSTEM_ALERT_WINDOW allow")

# --- Pomodoro läuft über einer anderen App und endet mit Signal
config(focus=0.3)
other_app()
check("Fenster im Leerlauf über anderer App", wait(window))
shot("02-fenster-bereit")
tap("Start")
check("Start im Fenster", phase() == "focus", prefs())
shot("03-fenster-laeuft")
tap("Pause")
check("Pause im Fenster", prefs().get("running") == "false", prefs())
tap("Weiter")
check("Weiter im Fenster", prefs().get("running") == "true")
check("Ende wird erkannt", wait(lambda: phase() == "choice", 40), prefs())
time.sleep(3)
shot("04-fenster-fertig")
ss = data("sessions.json") or []
check("Genau ein Eintrag mit voller Dauer", len(ss) == 1 and ss[0]["min"] == 0.3 and ss[0]["done"], ss)
check("Ton gespielt", "chime played" in adb("logcat", "-d", "-s", "Pomodoro"))
tap("Break")
shot("05-fenster-auswahl")
check("Short/Long zur Wahl", find("Short 5") and find("Long 15"))
tap("Short 5")
check("Break läuft", phase() == "break")
tap("Skip")
check("Break übersprungen", phase() == "idle")

# --- Fenster verschieben und ausblenden
n = find("study")
if n:
    sh(f"input swipe {n[2]} {n[3]} {n[2] - 500} {n[3] + 900} 600")
    time.sleep(1)
    m = find("study")
    check("Fenster verschiebbar", m and abs(m[2] - n[2] + 500) < 60 and abs(m[3] - n[3] - 900) < 60, (n, m))
tap("Fenster ausblenden")
check("Fenster ausgeblendet", wait(lambda: not window(), 5))

# --- Tiefschlaf und beendeter Prozess: der Wecker muss trotzdem kommen
config(focus=0.6)
launch()
check("Kein Fenster, solange die App offen ist", not window())
tap("Start")
shot("06-app-laeuft")
sh("input keyevent KEYCODE_HOME")
adb("root")
adb("wait-for-device")
time.sleep(1)
pid = sh(f"pidof {PKG}").strip()
sh(f"kill -9 {pid}")
sh("input keyevent KEYCODE_SLEEP")
sh("dumpsys battery unplug; dumpsys deviceidle force-idle")
check("Wecker weckt die beendete App im Tiefschlaf", wait(lambda: phase() == "choice", 60), prefs())
check("Eintrag auch nach beendetem Prozess", len(data("sessions.json") or []) == 2)
sh("dumpsys deviceidle unforce; dumpsys battery reset")
sh("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")

# --- App-Update während eines laufenden Pomodoros
config(focus=0.8)
launch()
tap("Start")
adb("install", "-r", APK, check=True)
check("Läuft nach App-Update weiter", wait(lambda: phase() == "choice", 70), prefs())
check("Drei Einträge", len(data("sessions.json") or []) == 3)

# --- Boox räumt auf: Fenster, Dienst oder ganzer Prozess verschwinden mitten im Pomodoro
def diag():
    return sh(f"run-as {PKG} cat files/ereignisse.log")


config(focus=25.0)
launch()
tap("Start")
other_app()
check("Fenster während des Pomodoros", wait(window))
config(stop_service="1")
check("Fenster nach beendetem Dienst kurz weg", wait(lambda: not window(), 5))
check("Wächter holt beendeten Dienst zurück", wait(window, 100), diag()[-600:])
check("Protokoll: Wächter", "Wächter: Dienst fehlte" in diag())
config(drop_window="1")
wait(lambda: not window(), 3)
check("Vom System entferntes Fenster kommt zurück", wait(window, 10), diag()[-600:])
check("Protokoll: Fenster entfernt", "Fenster vom System entfernt" in diag())
pid = sh(f"pidof {PKG}").strip()
sh(f"kill -9 {pid}")
check("Fenster nach beendetem Prozess wieder da", wait(lambda: sh(f"pidof {PKG}").strip() not in ("", pid)
                                                   and window(), 100), diag()[-600:])
check("Protokoll nennt Endgrund", "Vorher beendet" in diag(), diag()[-600:])
check("Pomodoro läuft weiter", phase() == "focus" and prefs().get("running") == "true", prefs())

# --- „Stopp erzwingen“ durch einen Systemdienst, wie es das Boox-Protokoll zeigt
def alarms():
    """Nur wirklich gestellte Endwecker; dumpsys führt auch gelöschte in der Statistik."""
    return len(re.findall(r"#\d+: Alarm\{[^}\n]*" + re.escape(PKG) + r"\}\s+tag=\S*\.AlarmReceiver",
                          sh("dumpsys alarm")))


def force_stop():
    """Stoppt wie das Boox und wartet, bis ein neuer Prozess wieder ein Fenster zeigt."""
    old, t0 = sh(f"pidof {PKG}").strip(), time.time()
    sh(f"am force-stop {PKG}")
    ok = wait(lambda: sh(f"pidof {PKG}").strip() not in ("", old) and window(), 45)
    print(f"        nach {time.time() - t0:.1f} s", flush=True)
    return ok


check("Endwecker gestellt", alarms() > 0)
sh(f"am force-stop {PKG}")
check("Stopp löscht Fenster und Wecker", wait(lambda: not window(), 5) and alarms() == 0, alarms())
time.sleep(15)
check("Ohne Schutz kommt nichts zurück", not window() and not sh(f"pidof {PKG}").strip())
launch()
check("App bietet den Schutz an", wait(lambda: find("Schutz einschalten")), diag()[-600:])
shot("06b-schutz")
tap("Schutz einschalten")
time.sleep(2)
shot("06c-benachrichtigungszugriff")
sh(f"cmd notification allow_listener {PKG}/{PKG}.KeepAlive")
print("\n".join(x for x in sh("dumpsys notification").splitlines() if "KeepAlive" in x or "NotificationListenerFilter" in x)[:1500], flush=True)
launch()
check("Hinweis verschwindet mit dem Schutz", wait(lambda: not find("Schutz einschalten")))
for n in (1, 2, 3):   # das Boox stoppt die App alle paar Minuten, es muss jedes Mal klappen
    other_app()
    check(f"Fenster vor Stopp {n}", wait(window))
    check(f"Fenster nach Stopp {n} von selbst zurück", force_stop(), diag()[-600:])
    check(f"Endwecker nach Stopp {n} neu gestellt", wait(lambda: alarms() > 0, 5))
check("Pomodoro läuft nach den Stopps weiter", phase() == "focus" and prefs().get("running") == "true", prefs())
print(diag()[-3500:], flush=True)
config(reset="1")   # ohne Eintrag beenden, damit die Zählung unten stimmt
def chimes():
    return adb("logcat", "-d", "-s", "Pomodoro").count("chime played")


before = chimes()
config(short=0.5, act="short")   # eine Pause zählt nicht in die Statistik
check("Pause läuft", wait(lambda: phase() == "break"))
check("Fenster nach Stopp in der Pause zurück", force_stop(), diag()[-600:])
check("Signal kommt trotz Stopp", wait(lambda: chimes() == before + 1, 45), prefs())
check("Pause ist zu Ende", phase() == "idle")

# --- Sync mit dem echten Laptop-Code
srv = fake_github.FakeGitHub(8765, "0.0.0.0")
threading.Thread(target=srv.serve_forever, daemon=True).start()
sync.API = srv.url
lap = Path(tempfile.mkdtemp())
sync.store_token(lap, fake_github.TOKEN)
today = datetime.now().strftime("%Y-%m-%d")
lines = [json.dumps({"id": "lap1", "start": f"{today}T08:00:00", "min": 60, "task": "study", "done": True}),
         json.dumps({"id": "lap2", "start": f"{today}T09:00:00", "min": 50, "task": "anki", "done": True})]
tasks = [{"id": "study", "name": "study", "goal": 2.0}, {"id": "anki", "name": "Anki", "goal": 1.0}]
sync.run(lap, lines, tasks, 100.0)
launch()
config(focus=60.0, api="http://10.0.2.2:8765", token=fake_github.TOKEN, sync="1")
check("Boox lädt Laptop-Zeiten", wait(lambda: len(data("remote.json") or {}) == 1), prefs().get("sync_error"))
r = sync.run(lap, lines, tasks, 100.0)
boox = [f["data"] for f in sync.remote_files(lap).values()]
check("Laptop lädt Boox-Zeiten", len(boox) == 1 and len(boox[0]["sessions"]) == 3, boox)
check("Boox-Protokoll kommt am Laptop an", "Dienst gestartet" in (boox[0].get("log") or "") if boox else False)
check("Boox übernimmt Aufgaben vom Laptop", "Anki" in prefs().get("tasks", ""), prefs().get("tasks"))
tap("Statistik")
shot("07-statistik")
texts = [x[0] for x in nodes()]
check("Statistik zählt beide Geräte", "1h 51m" in texts, texts)
tap("Einträge")
shot("08-eintraege")
check("Laptop-Eintrag in der Liste", any("laptop" in t for t in [x[0] for x in nodes()]))
gone = [n for n in nodes() if n[1] == "Eintrag löschen"]
row = find("50m")
if row and gone:
    x = min(gone, key=lambda g: abs(g[3] - row[3]))
    sh(f"input tap {x[2]} {x[3]}")
    time.sleep(1)
    b = next((n for n in nodes() if n[0].lower() == "löschen"), None)
    if b:
        sh(f"input tap {b[2]} {b[3]}")


def deleted_on_laptop():
    sync.run(lap, lines, tasks, 100.0)
    return "lap2" in sync.all_deleted(lap)


check("Löschen auf dem Boox kommt am Laptop an", wait(deleted_on_laptop), sync.all_deleted(lap))

# --- Nachtragen
field = wait(lambda: next((x for x in nodes() if x[0] == "Dauer"), None), 5)
if field:
    sh(f"input tap {field[2]} {field[3]}; input text 1:30; input keyevent KEYCODE_ESCAPE")
    time.sleep(1)
    tap("Hinzufügen")
ss = data("sessions.json") or []
check("Nachtragen mit 1:30 = 90 min", len(ss) == 4 and ss[-1]["min"] == 90 and ss[-1].get("manual"), ss[-1:])
tap("Einstellungen")
time.sleep(1)
shot("09-einstellungen")
sh("input swipe 900 2200 900 300 300")
time.sleep(1)
shot("10-einstellungen-unten")
config(focus=25.0)
tap("Timer")
for name, size in (("11-halb-hoch", "930x2480"), ("12-halb-quer", "1860x1240"), ("13-quer", "2480x1860")):
    sh(f"wm size {size}")
    time.sleep(3)
    shot(name)
sh("wm size 930x2480")
time.sleep(2)
for t in ("Statistik", "Einträge", "Einstellungen"):
    tap(t)
    shot(f"14-halb-{t}")

# --- Die fertige, auf dem Laptop signierte APK
signed = Path(APK).with_name("signed.apk")
if signed.exists():
    sh("wm size 1860x2480")
    adb("uninstall", PKG)
    adb("install", str(signed), check=True)
    sh(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    launch()
    tap("Start")
    check("Signierte APK läuft", wait(lambda: find("Pause")))
    shot("15-signierte-apk")

log = adb("logcat", "-d")
(OUT / "logcat.txt").write_text("\n".join(x for x in log.splitlines()
                                          if "omodoro" in x or "AndroidRuntime" in x), encoding="utf-8")
check("Kein Absturz", "FATAL EXCEPTION" not in log,
      "\n".join(x for x in log.splitlines() if "AndroidRuntime" in x)[:3000])
print(f"\n{len(failed)} Fehler: {failed}" if failed else "\nAlles bestanden", flush=True)
sys.exit(1 if failed else 0)
