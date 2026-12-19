package app.minimalpomodoro;

import java.time.LocalDateTime;

/** Ein Eintrag der Statistik (eigener oder von einem anderen Gerät). */
final class Entry {
    final String id, task, kind, device;   // device == null: eigener Eintrag
    final LocalDateTime start;
    final double min;

    Entry(String id, LocalDateTime start, double min, String task, String kind, String device) {
        this.id = id;
        this.start = start;
        this.min = min;
        this.task = task;
        this.kind = kind;
        this.device = device;
    }
}
