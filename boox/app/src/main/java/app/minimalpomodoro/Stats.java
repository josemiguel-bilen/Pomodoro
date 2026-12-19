package app.minimalpomodoro;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;

/** Rechenregeln der Statistik, dieselben wie in pomodoro.py. Reines Java, per JUnit getestet. */
final class Stats {
    private Stats() {}

    /** Minuten pro Tag; abgezogene Zeit kann einen Tag nie unter 0 drücken. */
    static TreeMap<LocalDate, Double> daily(List<Entry> entries, String task) {
        TreeMap<LocalDate, Double> days = new TreeMap<>();
        for (Entry e : entries)
            if (task == null || task.equals(e.task)) days.merge(e.start.toLocalDate(), e.min, Double::sum);
        days.values().removeIf(m -> m <= 1e-9);
        return days;
    }

    static double day(TreeMap<LocalDate, Double> days, LocalDate d) {
        Double m = days.get(d);
        return m == null ? 0 : m;
    }

    static double week(TreeMap<LocalDate, Double> days, LocalDate today) {
        LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        double sum = 0;
        for (double m : days.tailMap(monday, true).values()) sum += m;
        return sum;
    }

    /** {aktuelle Streak, Rekord}; ein noch leerer heutiger Tag bricht die Streak nicht. */
    static int[] streaks(TreeMap<LocalDate, Double> days, LocalDate today) {
        LocalDate d = day(days, today) >= 1 ? today : today.minusDays(1);
        int current = 0;
        while (day(days, d) >= 1) {
            current++;
            d = d.minusDays(1);
        }
        int longest = 0, run = 0;
        LocalDate prev = null;
        for (LocalDate x : days.keySet()) {
            if (day(days, x) < 1) continue;
            run = prev != null && prev.plusDays(1).equals(x) ? run + 1 : 1;
            longest = Math.max(longest, run);
            prev = x;
        }
        return new int[] {current, longest};
    }

    /** Schnitt pro Tag über die letzten n Tage, bei kurzer Historie nur seit dem ersten Eintrag. */
    static double average(TreeMap<LocalDate, Double> days, LocalDate today, int n) {
        if (days.isEmpty()) return 0;
        long span = Math.max(1, Math.min(n, ChronoUnit.DAYS.between(days.firstKey(), today) + 1));
        double sum = 0;
        for (int i = 0; i < span; i++) sum += day(days, today.minusDays(i));
        return sum / span;
    }

    static String hm(double minutes) {
        int m = (int) (Math.abs(minutes) + 1e-6);
        String sign = minutes < 0 ? "−" : "";
        return sign + (m < 60 ? m + "m" : String.format(Locale.ROOT, "%dh %02dm", m / 60, m % 60));
    }

    /** "90", "1:30" (h:mm), "1,5h", "-20" -> Minuten; sonst NumberFormatException. */
    static double duration(String text) {
        String t = text.trim().toLowerCase(Locale.ROOT).replace(" ", "").replace(',', '.');
        double sign = t.startsWith("-") ? -1 : 1;
        t = t.replaceFirst("^[+-]", "");
        if (t.endsWith("min")) t = t.substring(0, t.length() - 3);
        double min;
        if (t.endsWith("h")) {
            min = Double.parseDouble(t.substring(0, t.length() - 1)) * 60;
        } else if (t.contains(":")) {
            String[] p = t.split(":", -1);
            int mm = Integer.parseInt(p[1]);
            if (p.length != 2 || mm < 0 || mm > 59) throw new NumberFormatException(text);
            min = (p[0].isEmpty() ? 0 : Integer.parseInt(p[0])) * 60 + mm;
        } else {
            min = Double.parseDouble(t);
        }
        if (!(min > 0 && min <= 24 * 60)) throw new NumberFormatException(text);
        return sign * Math.round(min * 100) / 100.0;
    }

    /** Anzeige in ganzen Minuten, aufgerundet: E-Ink wird nur einmal pro Minute neu gezeichnet. */
    static long minutesLeft(long ms) {
        return Math.max(0, (ms + 59_999) / 60_000);
    }

    /** Millisekunden, bis sich minutesLeft ändert. */
    static long untilNextMinute(long ms) {
        return ms <= 0 ? 0 : ms - (minutesLeft(ms) - 1) * 60_000;
    }
}
