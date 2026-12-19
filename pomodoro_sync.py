"""Abgleich der Lernzeiten zwischen Geräten über ein privates GitHub-Repo.

Jedes Gerät schreibt nur seine eigene Datei (pomodoro-<gerät>-<id>.json) und liest
die der anderen. So gibt es keine Konflikte, und eine Neuinstallation überschreibt
nie alte Daten: Sie bekommt eine neue id und liest die alte Datei einfach mit.

Dateiformat (gleich in der Android-App, siehe boox/.../Sync.java):
    {"v": 1, "device": "laptop", "tasks": [...], "tasks_updated": 0,
     "deleted": ["id", ...], "sessions": [{"id", "start", "end", "min", "task", ...}]}
"""

from __future__ import annotations

import base64
import hashlib
import json
import os
import sys
import threading
import urllib.error
import urllib.request
import uuid
from pathlib import Path

REPO_NAME = "pomodoro-sync"
API = os.environ.get("POMODORO_SYNC_API", "https://api.github.com")
NEW_REPO_URL = (f"https://github.com/new?name={REPO_NAME}&visibility=private"
                "&description=Pomodoro-Lernzeiten")
NEW_TOKEN_URL = ("https://github.com/settings/personal-access-tokens/new"
                 "?name=Pomodoro&description=Pomodoro-Sync&expires_in=366&contents=write")

_lock = threading.Lock()


class SyncError(Exception):
    """Fehler mit einer Meldung, die direkt angezeigt werden kann."""


# --------------------------------------------------------------- Dateien ----


def _read_json(path: Path, default):
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        return data if isinstance(data, type(default)) else default
    except (OSError, ValueError):
        return default


def _write_json(path: Path, data) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
    tmp.replace(path)


def ident(entry: dict, raw: str) -> str:
    """Feste Kennung; alte Einträge ohne id bekommen sie aus ihrem Inhalt."""
    return str(entry.get("id") or "h" + hashlib.sha1(raw.strip().encode()).hexdigest()[:16])


def remote_files(data_dir: Path) -> dict[str, dict]:
    """Zuletzt geladene Stände der anderen Geräte: {dateiname: {"sha", "data"}}."""
    return _read_json(data_dir / "remote.json", {})


def own_deleted(data_dir: Path) -> list[str]:
    return _read_json(data_dir / "deleted.json", [])


def set_deleted(data_dir: Path, entry_id: str, deleted: bool) -> None:
    ids = [i for i in own_deleted(data_dir) if i != entry_id]
    if deleted:
        ids.append(entry_id)
    _write_json(data_dir / "deleted.json", ids)


def all_deleted(data_dir: Path) -> set[str]:
    ids = set(own_deleted(data_dir))
    for f in remote_files(data_dir).values():
        ids.update(str(i) for i in f.get("data", {}).get("deleted", []))
    return ids


# ------------------------------------------------------------- Schlüssel ----


def _dpapi(data: bytes, protect: bool) -> bytes:
    """Mit dem Windows-Konto ver-/entschlüsseln (nur dieser Nutzer kann es lesen)."""
    import ctypes
    from ctypes import wintypes

    class Blob(ctypes.Structure):
        _fields_ = [("n", wintypes.DWORD), ("p", ctypes.POINTER(ctypes.c_char))]

    buf = ctypes.create_string_buffer(data, len(data))
    src, dst = Blob(len(data), ctypes.cast(buf, ctypes.POINTER(ctypes.c_char))), Blob()
    crypt = ctypes.windll.crypt32
    fn = crypt.CryptProtectData if protect else crypt.CryptUnprotectData
    if not fn(ctypes.byref(src), None, None, None, None, 1, ctypes.byref(dst)):
        raise OSError("DPAPI fehlgeschlagen")
    try:
        return ctypes.string_at(dst.p, dst.n)
    finally:
        ctypes.windll.kernel32.LocalFree(ctypes.cast(dst.p, ctypes.c_void_p))


def load_settings(data_dir: Path) -> dict:
    return _read_json(data_dir / "sync.json", {})


def save_settings(data_dir: Path, settings: dict) -> None:
    _write_json(data_dir / "sync.json", settings)


def connected(data_dir: Path) -> bool:
    return bool(load_settings(data_dir).get("token"))


def store_token(data_dir: Path, token: str) -> None:
    raw = token.strip().encode()
    if sys.platform.startswith("win"):
        raw = _dpapi(raw, True)
    s = load_settings(data_dir)
    s["token"] = base64.b64encode(raw).decode()
    s.setdefault("file", f"pomodoro-laptop-{uuid.uuid4().hex[:6]}.json")
    s.pop("repo", None)
    s["error"] = ""
    save_settings(data_dir, s)


def disconnect(data_dir: Path) -> None:
    """Schlüssel vergessen. Bereits geladene Zeiten und die Dateikennung bleiben."""
    s = load_settings(data_dir)
    for k in ("token", "repo", "error"):
        s.pop(k, None)
    save_settings(data_dir, s)


def _token(settings: dict) -> str:
    try:
        raw = base64.b64decode(settings["token"])
        return (_dpapi(raw, False) if sys.platform.startswith("win") else raw).decode()
    except (OSError, ValueError, KeyError):
        raise SyncError("Der Schlüssel ist nicht lesbar. Bitte neu verbinden.") from None


# ---------------------------------------------------------------- GitHub ----


def _call(token: str, method: str, path: str, body: dict | None = None,
          accept: str = "application/vnd.github+json") -> bytes:
    req = urllib.request.Request(
        API + path, method=method,
        data=None if body is None else json.dumps(body).encode(),
        headers={"Authorization": f"Bearer {token}", "Accept": accept,
                 "User-Agent": "pomodoro-sync", "X-GitHub-Api-Version": "2022-11-28",
                 "Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=15) as resp:
        return resp.read()


def blob_sha(data: bytes) -> str:
    return hashlib.sha1(b"blob %d\0" % len(data) + data).hexdigest()


def _listing(token: str, repo: str) -> dict[str, str]:
    try:
        items = json.loads(_call(token, "GET", f"/repos/{repo}/contents/"))
    except urllib.error.HTTPError as exc:
        if exc.code == 404:   # Repo ist noch leer
            return {}
        raise
    return {i["name"]: i["sha"] for i in items
            if i["name"].startswith("pomodoro-") and i["name"].endswith(".json")}


def _find_repo(token: str) -> str:
    login = json.loads(_call(token, "GET", "/user"))["login"]
    repo = f"{login}/{REPO_NAME}"
    try:
        info = json.loads(_call(token, "GET", f"/repos/{repo}"))
    except urllib.error.HTTPError as exc:
        if exc.code == 404:
            raise SyncError(f"Das Repo „{REPO_NAME}“ gibt es nicht, oder der Schlüssel hat "
                            "keinen Zugriff darauf.") from None
        raise
    if not info.get("private"):   # nie Lernzeiten in ein öffentliches Repo laden
        raise SyncError(f"Das Repo „{REPO_NAME}“ ist öffentlich. Bitte auf privat stellen.")
    return repo


def own_payload(data_dir: Path, lines: list[str], tasks: list, tasks_updated: float) -> bytes:
    sessions = []
    for raw in lines:
        try:
            entry = json.loads(raw)
            entry["id"] = ident(entry, raw)
            sessions.append(entry)
        except (ValueError, TypeError, AttributeError):
            continue
    return json.dumps({"v": 1, "device": "laptop", "tasks": tasks,
                       "tasks_updated": tasks_updated, "deleted": own_deleted(data_dir),
                       "sessions": sessions}, ensure_ascii=False, indent=0).encode()


def run(data_dir: Path, lines: list[str], tasks: list, tasks_updated: float) -> dict:
    """Einmal abgleichen. Ergebnis: {"changed": bool, "tasks": neuere Aufgaben oder None, ...}"""
    with _lock:
        settings = load_settings(data_dir)
        try:
            result = _run(data_dir, settings, lines, tasks, tasks_updated)
            settings["error"] = ""
            return result
        except SyncError as exc:
            settings["error"] = str(exc)
            raise
        except urllib.error.HTTPError as exc:
            msg = {401: "Der Schlüssel ist ungültig oder abgelaufen. Bitte neu verbinden.",
                   403: "GitHub lehnt den Zugriff ab. Der Schlüssel braucht „Contents: "
                        "Read and write“."}.get(exc.code, f"GitHub meldet Fehler {exc.code}.")
            settings["error"] = msg
            raise SyncError(msg) from None
        except (OSError, ValueError, KeyError, TypeError, AttributeError) as exc:
            msg = ("Keine Verbindung. Der nächste Abgleich holt es nach."
                   if isinstance(exc, OSError) else "Unerwartete Antwort von GitHub.")
            settings["error"] = msg
            raise SyncError(msg) from None
        finally:
            # wurde währenddessen getrennt, den Schlüssel nicht wieder zurückschreiben
            if load_settings(data_dir).get("token") == settings.get("token"):
                save_settings(data_dir, settings)


def _run(data_dir: Path, settings: dict, lines, tasks, tasks_updated) -> dict:
    from datetime import datetime

    token = _token(settings)
    # bei jedem Lauf prüfen, damit ein öffentlich gestelltes Repo sofort auffällt
    repo = settings["repo"] = _find_repo(token)
    own = settings["file"]
    payload = own_payload(data_dir, lines, tasks, tasks_updated)

    for attempt in range(2):
        files = _listing(token, repo)
        if files.get(own) == blob_sha(payload):
            break
        body = {"message": "Lernzeiten aktualisiert (Laptop)",
                "content": base64.b64encode(payload).decode()}
        if own in files:
            body["sha"] = files[own]
        try:
            _call(token, "PUT", f"/repos/{repo}/contents/{own}", body)
            break
        except urllib.error.HTTPError as exc:
            if exc.code not in (409, 422) or attempt:
                raise

    old = remote_files(data_dir)
    new = {}
    for name, sha in files.items():
        if name == own:
            continue
        if old.get(name, {}).get("sha") == sha:
            new[name] = old[name]
            continue
        data = json.loads(_call(token, "GET", f"/repos/{repo}/contents/{name}",
                                accept="application/vnd.github.raw+json"))
        if not isinstance(data, dict) or not isinstance(data.get("sessions"), list):
            raise ValueError("Format")
        new[name] = {"sha": sha, "data": data}
    changed = new != old
    if changed:
        _write_json(data_dir / "remote.json", new)

    newest = max((f["data"] for f in new.values()),
                 key=lambda d: float(d.get("tasks_updated") or 0), default=None)
    newer = None
    if newest and float(newest.get("tasks_updated") or 0) > float(tasks_updated or 0):
        good = [{"id": str(t["id"]), "name": str(t["name"]), "goal": float(t.get("goal") or 0)}
                for t in newest.get("tasks", []) if t.get("id") and t.get("name")]
        if good:
            newer = {"tasks": good, "tasks_updated": float(newest["tasks_updated"])}
    settings["last"] = datetime.now().isoformat(timespec="seconds")
    return {"changed": changed, "tasks": newer, "devices": len(new)}
