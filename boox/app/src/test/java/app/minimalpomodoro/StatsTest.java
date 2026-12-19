package app.minimalpomodoro;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.TreeMap;

/** Dieselben Fälle wie tests/test_pomodoro.py, damit beide Geräte dasselbe ausrechnen. */
public class StatsTest {
    private static Entry e(String start, double min, String task) {
        return new Entry(start + min, LocalDateTime.parse(start), min, task, "", null);
    }

    @Test
    public void dailyTotalsNeverNegative() {
        List<Entry> all = List.of(e("2026-11-20T09:00", 25, "study"), e("2026-11-20T09:00", 25, "work"),
                e("2026-11-20T09:00", -10, "study"), e("2026-11-21T09:00", 30, "study"),
                e("2026-11-21T09:00", -60, "study"));
        TreeMap<LocalDate, Double> d = Stats.daily(all, null);
        assertEquals(40, d.get(LocalDate.of(2026, 11, 20)), 1e-9);
        assertFalse(d.containsKey(LocalDate.of(2026, 11, 21)));
        assertEquals(25, Stats.daily(all, "work").get(LocalDate.of(2026, 11, 20)), 1e-9);
    }

    @Test
    public void streaks() {
        LocalDate today = LocalDate.of(2026, 11, 24);
        TreeMap<LocalDate, Double> d = new TreeMap<>();
        for (int i : new int[] {0, 1, 2, 5, 6, 7, 8}) d.put(today.minusDays(i), 30.0);
        assertArrayEquals(new int[] {3, 4}, Stats.streaks(d, today));
        d.remove(today);
        assertArrayEquals(new int[] {2, 4}, Stats.streaks(d, today));
    }

    @Test
    public void averagesAndWeek() {
        LocalDate tuesday = LocalDate.of(2026, 11, 24);
        TreeMap<LocalDate, Double> d = new TreeMap<>();
        d.put(tuesday, 60.0);
        d.put(tuesday.minusDays(1), 30.0);
        d.put(tuesday.minusDays(2), 30.0);   // Sonntag: zählt nicht zur Woche
        assertEquals(40, Stats.average(d, tuesday, 30), 1e-9);
        assertEquals(90, Stats.week(d, tuesday), 1e-9);
        assertEquals(0, Stats.average(new TreeMap<>(), tuesday, 30), 1e-9);
    }

    @Test
    public void durations() {
        assertEquals(90, Stats.duration("90"), 1e-9);
        assertEquals(90, Stats.duration("1:30"), 1e-9);
        assertEquals(90, Stats.duration("1,5h"), 1e-9);
        assertEquals(45, Stats.duration("45 min"), 1e-9);
        assertEquals(-20, Stats.duration("-0:20"), 1e-9);
        for (String bad : new String[] {"", "-", "0", "abc", "30h", "1:75", "25:00", "1:", "1:2:3"})
            assertThrows(bad, NumberFormatException.class, () -> Stats.duration(bad));
    }

    @Test
    public void minuteDisplay() {
        assertEquals(25, Stats.minutesLeft(1_500_000));
        assertEquals(1, Stats.minutesLeft(1));
        assertEquals(0, Stats.minutesLeft(0));
        assertEquals(60_000, Stats.untilNextMinute(1_500_000));
        assertEquals(1, Stats.untilNextMinute(60_001));
        assertEquals("2h 05m", Stats.hm(125));
        assertEquals("−20m", Stats.hm(-20));
    }

    @Test
    public void blobShaLikeGit() {   // git hash-object von "hello\n"
        assertEquals("ce013625030ba8dba906f756967f9e9ca394464a",
                Sync.blobSha("hello\n".getBytes(StandardCharsets.UTF_8)));
    }
}
