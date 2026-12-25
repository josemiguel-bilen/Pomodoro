"""Tests für den Pomodoro-Timer.

    python -m unittest discover -s tests

Die GUI-Tests brauchen ein Display und werden sonst übersprungen.
"""

import gc
import json
import os
import sys
import tempfile
import threading
import time
import unittest
from datetime import date, datetime, timedelta
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
sys.path.insert(0, str(Path(__file__).resolve().parent))
os.environ.setdefault("POMODORO_DATA", tempfile.mkdtemp())
gc.disable()   # Tk-Objekte nur im Hauptthread aufräumen, nicht in dem des Testservers

import fake_github  # noqa: E402
import pomodoro as p  # noqa: E402
import pomodoro_sync as sync  # noqa: E402


class TempData(unittest.TestCase):
    """Jeder Test bekommt einen leeren Datenordner."""

    def setUp(self):
        self._dir = tempfile.TemporaryDirectory()
        d = Path(self._dir.name)
        self._old = {k: getattr(p, k) for k in
                     ("DATA_DIR", "CONFIG_PATH", "SESSIONS_PATH", "CURRENT_PATH", "EVENT_LOG",
                      "ICON_PATH", "LOG_PATH")}
        p.DATA_DIR = d
        p.CONFIG_PATH = d / "config.json"
        p.SESSIONS_PATH = d / "sessions.jsonl"
        p.CURRENT_PATH = d / "current.json"
        p.EVENT_LOG = d / "ereignisse.log"
        p.ICON_PATH = d / "pomodoro.ico"
        p.LOG_PATH = d / "fehler.log"

    def tearDown(self):
        gc.collect()
        for k, v in self._old.items():
            setattr(p, k, v)
        self._dir.cleanup()


class TestParsing(unittest.TestCase):
    def test_minutes(self):
        self.assertEqual(p.parse_minutes("90"), 90)
        self.assertEqual(p.parse_minutes("1,5"), 1.5)
        self.assertEqual(p.parse_minutes("1:30"), 1.5)
        for bad in ["", "abc", "0", "-5", "2000"]:
            with self.assertRaises(ValueError, msg=bad):
                p.parse_minutes(bad)

    def test_signed_duration(self):
        self.assertEqual(p.parse_signed_duration("90"), 90)
        self.assertEqual(p.parse_signed_duration("1:30"), 90)   # h:mm
        self.assertEqual(p.parse_signed_duration("1:00"), 60)
        self.assertEqual(p.parse_signed_duration("-0:20"), -20)
        self.assertEqual(p.parse_signed_duration("1,5h"), 90)
        self.assertEqual(p.parse_signed_duration("2h"), 120)
        self.assertEqual(p.parse_signed_duration("-30"), -30)
        self.assertEqual(p.parse_signed_duration("45 min"), 45)
        for bad in ["", "-", "0", "abc", "30h", "1:75", "25:00"]:
            with self.assertRaises(ValueError, msg=bad):
                p.parse_signed_duration(bad)

    def test_day(self):
        today = date(2026, 11, 24)
        self.assertEqual(p.parse_day("heute", today), today)
        self.assertEqual(p.parse_day("", today), today)
        self.assertEqual(p.parse_day("gestern", today), date(2026, 11, 23))
        self.assertEqual(p.parse_day("20.11.", today), date(2026, 11, 20))
        self.assertEqual(p.parse_day("20.11.26", today), date(2026, 11, 20))
        self.assertEqual(p.parse_day("2026-11-01", today), date(2026, 11, 1))
        self.assertEqual(p.parse_day("28.12.", date(2027, 1, 3)), date(2026, 12, 28))
        for bad in ["25.11.2026", "morgen", "32.1.", "1.2.3.4"]:
            with self.assertRaises(ValueError, msg=bad):
                p.parse_day(bad, today)

    def test_clock_time(self):
        self.assertEqual(p.parse_clock_time(""), (12, 0))
        self.assertEqual(p.parse_clock_time("9:05"), (9, 5))
        self.assertEqual(p.parse_clock_time("14.30"), (14, 30))
        self.assertEqual(p.parse_clock_time("7"), (7, 0))
        with self.assertRaises(ValueError):
            p.parse_clock_time("25:00")

    def test_formatting(self):
        self.assertEqual(p.fmt_hm(45), "45m")
        self.assertEqual(p.fmt_hm(125), "2h 05m")
        self.assertEqual(p.fmt_clock(1500), "25:00")
        self.assertEqual(p.fmt_clock(3725), "1:02:05")
        self.assertEqual(p.fmt_min(2.5), "2:30")


def sess(start, minutes, task="study", **kw):
    s = {"start": start.isoformat(), "min": minutes, "task": task, "_start": start}
    s.update(kw)
    return s


class TestStats(unittest.TestCase):
    def test_daily_totals_and_negative(self):
        d = datetime(2026, 11, 20, 9)
        ss = [sess(d, 25), sess(d, 25, "work"), sess(d, -10), sess(d + timedelta(days=1), 30),
              sess(d + timedelta(days=1), -60)]
        days = p.daily_totals(ss)
        self.assertEqual(days[date(2026, 11, 20)], 40)
        self.assertNotIn(date(2026, 11, 21), days)        # nie unter 0
        self.assertEqual(p.daily_totals(ss, "work"), {date(2026, 11, 20): 25})

    def test_streaks(self):
        today = date(2026, 11, 24)
        days = {today - timedelta(days=i): 30 for i in (0, 1, 2, 5, 6, 7, 8)}
        self.assertEqual(p.streaks(days, today), (3, 4))
        # heute noch nichts gemacht -> Streak bis gestern zählt
        days.pop(today)
        self.assertEqual(p.streaks(days, today)[0], 2)

    def test_hour_histogram_splits_hours(self):
        ss = [sess(datetime(2026, 11, 24, 9, 40), 50), sess(datetime(2026, 11, 24, 10, 0), -10)]
        hist = p.hour_histogram(ss, None, datetime(2026, 11, 1))
        self.assertAlmostEqual(hist[9], 20)
        self.assertAlmostEqual(hist[10], 20)

    def test_window_sum_short_history(self):
        today = date(2026, 11, 24)
        days = {today: 60, today - timedelta(days=1): 30}
        self.assertEqual(p.window_sum(days, today, 30), (90, 2))


class TestStorage(TempData):
    def test_append_load_rewrite(self):
        for m in (25, 50, 10):
            self.assertTrue(p.append_session({"start": "2026-11-24T10:00:00", "min": m,
                                              "task": "study"}))
        ss = p.load_sessions()
        self.assertEqual([s["min"] for s in ss], [25, 50, 10])
        self.assertEqual([s["_line"] for s in ss], [0, 1, 2])
        p.rewrite_sessions(lambda lines: lines[:1] + lines[2:])
        self.assertEqual([s["min"] for s in p.load_sessions()], [25, 10])

    def test_corrupt_lines_are_skipped(self):
        p.SESSIONS_PATH.write_text('{"start": "2026-11-24T10:00:00", "min": 5}\nkaputt\n',
                                   encoding="utf-8")
        self.assertEqual(len(p.load_sessions()), 1)

    def test_current_roundtrip(self):
        p.write_current({"phase": "focus"})
        self.assertEqual(p.read_current(), {"phase": "focus"})
        p.write_current(None)
        self.assertIsNone(p.read_current())

    def test_icon(self):
        path = p.ensure_icon()
        data = path.read_bytes()
        self.assertEqual(data[:4], b"\x00\x00\x01\x00")
        self.assertIn(b"\x89PNG", data)


def boox(sessions, tasks=(), updated=0, deleted=()):
    return json.dumps({"v": 1, "device": "boox", "tasks": list(tasks), "tasks_updated": updated,
                       "deleted": list(deleted), "sessions": sessions}).encode()


class TestSync(TempData):
    def setUp(self):
        super().setUp()
        self.srv = fake_github.FakeGitHub()
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()
        self.addCleanup(self.srv.server_close)
        self.addCleanup(self.srv.shutdown)
        self.addCleanup(setattr, sync, "API", sync.API)
        sync.API = self.srv.url
        sync.store_token(p.DATA_DIR, fake_github.TOKEN)
        self.own = sync.load_settings(p.DATA_DIR)["file"]
        self.tasks = [{"id": "study", "name": "study", "goal": 2.0}]

    def run_sync(self, updated=1.0):
        return sync.run(p.DATA_DIR, p.read_session_lines(), self.tasks, updated)

    def test_token_is_not_stored_in_plain_text(self):
        text = (p.DATA_DIR / "sync.json").read_text()
        self.assertNotIn(fake_github.TOKEN, text)

    def test_upload_and_skip_when_unchanged(self):
        p.SESSIONS_PATH.write_text('{"start": "2026-11-24T10:00:00", "min": 5}\n')  # ohne id
        p.append_session({"start": "2026-11-24T11:00:00", "min": 25, "task": "study"})
        self.run_sync()
        up = self.srv.data(self.own)
        self.assertEqual([s["min"] for s in up["sessions"]], [5, 25])
        self.assertEqual([s["id"] for s in up["sessions"]], [s["_id"] for s in p.load_sessions()])
        self.run_sync()
        self.assertEqual(self.srv.puts, 1)

    def test_merge_and_delete_both_ways(self):
        p.append_session({"id": "l1", "start": "2026-11-24T11:00:00", "min": 25, "task": "study"})
        self.srv.files["pomodoro-boox-1.json"] = boox(
            [{"id": "b1", "start": "2026-11-24T12:00:00", "min": 50, "task": "study"},
             {"id": "b2", "start": "2026-11-24T14:00:00", "min": 10, "task": "study"}])
        self.assertTrue(self.run_sync()["changed"])
        self.assertFalse(self.run_sync()["changed"])
        self.assertEqual(p.daily_totals(p.load_sessions()), {date(2026, 11, 24): 85})
        sync.set_deleted(p.DATA_DIR, "b2", True)          # hier gelöscht -> Boox erfährt es
        self.run_sync()
        self.assertEqual(self.srv.data(self.own)["deleted"], ["b2"])
        self.srv.files["pomodoro-boox-1.json"] = boox(    # auf dem Boox gelöscht
            [{"id": "b1", "start": "2026-11-24T12:00:00", "min": 50, "task": "study"}],
            deleted=["l1"])
        self.run_sync()
        self.assertEqual([s["_id"] for s in p.load_sessions()], ["b1"])

    def test_newer_tasks_win(self):
        self.srv.files["pomodoro-boox-1.json"] = boox([], [{"id": "a", "name": "anki"}], 5)
        self.assertEqual(self.run_sync(updated=1)["tasks"]["tasks"],
                         [{"id": "a", "name": "anki", "goal": 0.0}])
        self.assertIsNone(self.run_sync(updated=9)["tasks"])

    def test_conflict_is_retried(self):
        self.srv.conflicts = 1
        self.run_sync()
        self.assertEqual(self.srv.puts, 1)

    def test_refuses_public_repo(self):
        self.srv.private = False
        with self.assertRaisesRegex(sync.SyncError, "öffentlich"):
            self.run_sync()
        self.assertEqual(self.srv.files, {})

    def test_error_messages(self):
        self.srv.exists = False
        with self.assertRaisesRegex(sync.SyncError, "keinen Zugriff"):
            self.run_sync()
        sync.store_token(p.DATA_DIR, "falsch")
        with self.assertRaisesRegex(sync.SyncError, "ungültig"):
            self.run_sync()
        sync.API = "http://127.0.0.1:1"
        with self.assertRaisesRegex(sync.SyncError, "Keine Verbindung"):
            self.run_sync()

    def test_bad_remote_file_keeps_last_good_state(self):
        self.srv.files["pomodoro-boox-1.json"] = boox(
            [{"id": "b1", "start": "2026-11-24T12:00:00", "min": 50, "task": "study"}])
        self.run_sync()
        self.srv.files["pomodoro-boox-1.json"] = b"kaputt"
        with self.assertRaises(sync.SyncError):
            self.run_sync()
        self.assertEqual(len(p.load_sessions()), 1)


def _display_available():
    try:
        r = p.tk.Tk()
        r.destroy()
        return True
    except p.tk.TclError:
        return False


@unittest.skipUnless(_display_available(), "kein Display")
class TestApp(TempData):
    def make_app(self, **cfg):
        cfg.setdefault("sound", False)
        p.CONFIG_PATH.write_text(json.dumps(cfg), encoding="utf-8")
        app = p.PomodoroApp()
        app.start_watchdog = lambda: None
        self.addCleanup(lambda: app.winfo_exists() and app.destroy())
        app.update()
        return app

    def test_flow_focus_choice_break(self):
        app = self.make_app(focus=25)
        app.act("start")
        self.assertEqual((app.phase, app.running), ("focus", True))
        self.assertIsNotNone(p.read_current())
        app.deadline = p.clock() - 1          # Zeit ist um
        app._tick()
        self.assertEqual(app.phase, "choice")
        self.assertIsNone(p.read_current())
        self.assertEqual(p.load_sessions()[0]["min"], 25)
        app.act("break")
        app.act("long")
        self.assertEqual((app.phase, app.break_kind), ("break", "long"))
        app.act("skip")
        self.assertEqual(app.phase, "idle")

    def test_stop_counts_real_time(self):
        app = self.make_app(focus=25)
        app.act("start")
        app.deadline -= 5 * 60                 # 5 Minuten gelernt
        app.act("stop")
        self.assertAlmostEqual(p.load_sessions()[0]["min"], 5, places=1)
        self.assertGreater(app.today_minutes(), 4.9)

    def test_recover_running_focus(self):
        p.write_current({"phase": "focus", "task": "study", "start": datetime.now().isoformat(),
                         "duration": 1500, "running": True, "remaining": 1200,
                         "clock": p.clock() - 60, "wall": time.time() - 60})
        app = self.make_app()
        self.assertEqual(app.phase, "focus")
        self.assertAlmostEqual(app.remaining, 1140, delta=2)   # Ausfallzeit zählt mit

    def test_recover_after_reboot_counts_until_checkpoint(self):
        p.write_current({"phase": "focus", "task": "work",
                         "start": (datetime.now() - timedelta(hours=1)).isoformat(),
                         "duration": 1500, "running": True, "remaining": 900,
                         "clock": p.clock() + 10_000, "wall": time.time() - 3600})
        app = self.make_app()
        self.assertEqual(app.phase, "idle")
        s = p.load_sessions()[0]
        self.assertEqual((s["min"], s["task"], s.get("recovered")), (10, "work", True))

    def reboot_state(self):
        p.write_current({"phase": "focus", "task": "work",
                         "start": (datetime.now() - timedelta(hours=1)).isoformat(timespec="seconds"),
                         "duration": 1500, "running": False, "remaining": 900,
                         "clock": p.clock() + 10_000, "wall": time.time() - 1800})

    def test_recover_after_reboot_with_sync(self):
        """v2.1 startete mit verbundenem Sync nach einem Neustart nicht mehr."""
        sync.store_token(p.DATA_DIR, fake_github.TOKEN)
        self.addCleanup(setattr, sync, "API", sync.API)
        sync.API = "http://127.0.0.1:9"
        self.reboot_state()
        app = self.make_app()
        self.assertEqual(app.phase, "idle")
        s, = p.load_sessions()
        self.assertEqual(s["min"], 10)
        self.assertLess(datetime.fromisoformat(s["end"]), datetime.now() - timedelta(minutes=29))
        self.assertIsNone(p.read_current())

    def test_duplicates_from_failed_starts_are_removed(self):
        self.reboot_state()
        st = p.read_current()
        base = {"start": st["start"], "min": 10.0, "task": "work", "done": False, "recovered": True}
        other = {"start": "2026-12-01T10:00:00", "min": 60.0, "task": "work", "done": True}
        manual = {"start": "2026-12-01T12:00:00", "min": 30.0, "task": "work", "done": True, "manual": True}
        for e in [other, manual, manual] + [base] * 5:
            p.append_session(dict(e))
        before = p.SESSIONS_PATH.read_bytes()
        app = self.make_app()   # Zwischenstand liegt noch da: kein sechster Eintrag
        self.assertEqual(sorted(s["min"] for s in p.load_sessions()), [10, 30, 30, 60])
        self.assertIsNone(p.read_current())
        backup, = p.DATA_DIR.glob("sessions.sicherung-*.jsonl")
        self.assertEqual(backup.read_bytes(), before)
        self.assertEqual(p.drop_duplicate_recoveries(), 0)
        self.assertEqual(app.phase, "idle")

    def test_broken_recovery_does_not_block_start(self):
        self.reboot_state()
        old = p.PomodoroApp._log_focus
        self.addCleanup(setattr, p.PomodoroApp, "_log_focus", old)

        def boom(*a, **k):
            raise RuntimeError("kaputt")
        p.PomodoroApp._log_focus = boom
        app = self.make_app()
        self.assertEqual(app.phase, "idle")
        self.assertTrue((p.DATA_DIR / "current.defekt.json").exists())
        self.assertIsNone(p.read_current())

    def test_recover_after_standby_is_paused(self):
        p.write_current({"phase": "focus", "task": "study", "start": datetime.now().isoformat(),
                         "duration": 3600, "running": True, "remaining": 1800,
                         "clock": p.clock() - 10, "wall": time.time() - 7200})
        app = self.make_app()
        time.sleep(0.1)
        app.update()
        self.assertEqual((app.phase, app.running), ("focus", False))

    def test_sync_updates_widget(self):
        srv = fake_github.FakeGitHub()
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        self.addCleanup(srv.server_close)
        self.addCleanup(srv.shutdown)
        self.addCleanup(setattr, sync, "API", sync.API)
        sync.API = srv.url
        srv.files["pomodoro-boox-1.json"] = boox(
            [{"id": "b1", "start": datetime.now().isoformat(timespec="seconds"), "min": 30,
              "task": "x1", "done": True}], [{"id": "x1", "name": "anki", "goal": 1}], 99)
        app = self.make_app()
        sync.store_token(p.DATA_DIR, fake_github.TOKEN)
        app.open_edit("sync")
        app._start_sync()
        end = time.time() + 10
        while app._sync_thread is not None and time.time() < end:
            app.update()
            time.sleep(0.02)
        self.assertEqual(app.today_minutes(), 30)
        self.assertEqual(app.cfg["tasks"], [{"id": "x1", "name": "anki", "goal": 1.0}])
        self.assertEqual(app.cfg["active_task"], "x1")
        # fremden Eintrag löschen und zurückholen
        app.open_edit("history")
        app.edit_window._delete_entry(p.load_sessions()[0])
        self.assertEqual(app.today_minutes(), 0)
        app.edit_window._undo_delete()
        self.assertEqual(app.today_minutes(), 30)

    def test_recover_expired_focus_counts_fully(self):
        p.write_current({"phase": "focus", "task": "study", "start": datetime.now().isoformat(),
                         "duration": 1500, "running": True, "remaining": 30,
                         "clock": p.clock() - 120, "wall": time.time() - 120})
        app = self.make_app()
        self.assertEqual(app.phase, "choice")
        self.assertEqual(p.load_sessions()[0]["min"], 25)

    def test_manual_entry_tab(self):
        app = self.make_app()
        app.open_edit("history")
        ew = app.edit_window
        ew.update()
        p.append_session({"start": datetime.now().replace(hour=8).isoformat(timespec="seconds"),
                          "min": 45.0, "task": "study", "done": True, "manual": True})
        app.refresh_today()
        self.assertEqual(app.today_minutes(), 45)
        entry = p.load_sessions()[0]
        ew._delete_entry(entry)
        self.assertEqual(p.load_sessions(), [])
        self.assertEqual(app.today_minutes(), 0)
        ew._undo_delete()
        self.assertEqual(len(p.load_sessions()), 1)
        for tab, _ in p.EditWindow.TABS:   # alle Tabs bauen sich fehlerfrei auf
            ew.show_tab(tab)
            ew.update()


if __name__ == "__main__":
    unittest.main()
