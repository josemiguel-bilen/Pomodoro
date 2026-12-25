# Pomodoro

Für Windows und, als eigene App mit schwebendem Fenster, für das [Boox](#boox-android).

Minimaler Pomodoro-Timer für Windows: ein kleines schwarzes Widget ohne Rahmen, in der
Mitte nur **Start**. Alles andere steckt im Bearbeitungsmodus (Rechtsklick).
Reines Python (Standardbibliothek + Tkinter), nichts nachzuinstallieren.

![Start](docs/widget-start.png) ![Läuft](docs/widget-running.png) ![Nach dem Pomodoro](docs/widget-choice.png)

## Einrichten

1. Python von [python.org](https://www.python.org/downloads/) installieren
   (beim Setup „Add python.exe to PATH“ und „tcl/tk and IDLE“ anhaken).
2. Einmal ausführen:

   ```
   pythonw pomodoro.py --install
   ```

   Das legt eine Verknüpfung **Pomodoro** auf dem Desktop und im Startmenü an
   (im Startmenü rechtsklicken → „An Taskleiste anheften“) und startet den Timer
   automatisch bei der Windows-Anmeldung. Rückgängig: `pythonw pomodoro.py --uninstall`.
   Autostart lässt sich auch unter *Bearbeiten → Timer* an- und ausschalten.

## Bedienung

| Aktion | So geht's |
|---|---|
| Pomodoro starten | **Start** klicken oder Leertaste |
| Pause / weiter | Klick auf die Zeit oder Leertaste |
| Stoppen | Maus übers Widget → *stop* (zählt mit der echten Dauer, ab 1 min) |
| Nach dem Pomodoro | **Start** (weiterlernen) oder **Break** → *Short* / *Long* |
| Aufgabe wechseln | Klick oben links (z. B. `study ▾`) |
| Verschieben | Widget ziehen |
| Bearbeiten, Statistik, Zeit nachtragen | Rechtsklick |

Unten rechts steht die heutige Lernzeit (nur Fokuszeit, keine Pausen).

## Bearbeitungsmodus

- **Timer** – Länge von Pomodoro, kurzer und langer Pause; nach wie vielen Pomodoros
  die lange Pause vorgeschlagen wird; Ton; immer im Vordergrund; Autostart.
- **Aufgaben** – z. B. `study`, `work`, mit optionalem Tagesziel in Stunden.
- **Look** – 8 Hintergründe mit jeweils passenden Button-Farben, Größe S/M/L.
- **Statistik** – heute, Woche, Streak, Ø pro Tag/Woche, aktive Tage, Heatmap der
  letzten 18 Wochen, Tageszeit-Verteilung, Tabelle pro Aufgabe mit Zielfortschritt;
  filterbar nach Aufgabe.
- **Einträge** – Zeit nachtragen (z. B. Lernen ohne Laptop; negative Dauer zieht Zeit
  ab) und einzelne Einträge löschen, mit Rückgängig.
- **Sync** – Abgleich mit dem Boox (siehe unten).

![Statistik](docs/statistik.png)
![Einträge](docs/eintraege.png)

## Boox (Android)

**[Pomodoro.apk herunterladen](https://github.com/josemiguel-bilen/Pomodoro/raw/HEAD/boox/Pomodoro.apk)**,
auf dem Boox öffnen und installieren. Beim ersten Start „Über anderen Apps anzeigen“
erlauben, dann bleibt der Timer als kleines Fenster über Anki und allen anderen Apps.

- Fenster: antippen öffnet die App, am Text ziehen verschiebt es, × blendet es aus, bis
  der Pomodoro endet oder die App wieder geöffnet wird.
- Das Boox stoppt Apps im Hintergrund mitunter ganz („Stopp erzwingen“). Mit
  *Einstellungen → Schutz einschalten* (Benachrichtigungszugriff) startet Android die App
  dann von selbst neu. Sie liest dabei keine Benachrichtigungen.
- Das Ende meldet ein Wecker mit Ton; das Fenster wird dabei schwarz. Kommt das Signal
  zu spät, unter *Einstellungen* das Energiesparen für die App ausschalten.
- Schwarz auf Weiß, Anzeige in Minuten: Der E-Ink-Bildschirm wird nur neu gezeichnet,
  wenn sich etwas ändert.
- Anders als am Laptop läuft der Timer bei ausgeschaltetem Bildschirm weiter.

### Sync einrichten

Beide Geräte gleichen Lernzeiten und Aufgaben über ein **privates** Repo `pomodoro-sync`
in deinem GitHub-Konto ab. Ist es öffentlich, verweigert die App den Upload.

1. Am Laptop: Rechtsklick → *Bearbeiten → Sync* und den drei Schritten folgen.
2. Auf dem Boox: *Einstellungen → Abgleich mit dem Laptop*. Das Repo gibt es dann schon,
   also nur einen zweiten Schlüssel erstellen und einfügen.

Die Schlüssel gelten ein Jahr. Danach meldet die App, dass ein neuer nötig ist.

### APK neu bauen

GitHub Actions baut und testet bei jeder Änderung unter `boox/` und legt die unsignierte
APK in den Branch `ci-output`. Signiert wird auf dem Laptop, dort liegt der Schlüssel:

```
python tools/sign_apk.py app-release-unsigned.apk boox/Pomodoro.apk
```

## Zuverlässigkeit

- Ein laufender Pomodoro wird alle 30 s gesichert. Nach Absturz oder Neustart läuft er
  einfach weiter; nach einem Ausschalten zählt die Zeit bis zum letzten Stand.
- Ein Wächter-Thread erkennt, wenn das Fenster hängt, und startet die App automatisch
  neu – ohne Zeitverlust.
- Standby (Laptop zugeklappt) zählt nicht als Lernzeit.
- Energiesparend: Im Leerlauf läuft kein Takt; während eines Pomodoros wird genau
  einmal pro Sekunde gezeichnet.

## Daten

Alles liegt in `%APPDATA%\MinimalPomodoro`:

| Datei | Inhalt |
|---|---|
| `config.json` | Einstellungen |
| `sessions.jsonl` | Statistik, ein Eintrag pro Pomodoro/Nachtrag |
| `sync.json`, `remote.json`, `deleted.json` | Sync: Schlüssel (verschlüsselt), Zeiten der anderen Geräte, gelöschte Einträge |
| `current.json` | laufender Pomodoro (nur während er läuft) |
| `ereignisse.log` | Fehler, Hänger, Wiederherstellungen |

## Tests

```
python -m unittest discover -s tests
```
