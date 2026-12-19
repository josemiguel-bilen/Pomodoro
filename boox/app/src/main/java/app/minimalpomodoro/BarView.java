package app.minimalpomodoro;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.TreeMap;

/** Lernzeit der letzten 14 Tage als Balken, mit Stundenwert darüber. */
final class BarView extends View {
    private static final int DAYS = 14;
    private final TreeMap<LocalDate, Double> days;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    BarView(Context c, TreeMap<LocalDate, Double> days) {
        super(c);
        this.days = days;
        paint.setColor(Color.BLACK);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(13 * c.getResources().getDisplayMetrics().scaledDensity);
        setContentDescription("Lernzeit der letzten 14 Tage");
    }

    @Override
    protected void onDraw(Canvas g) {
        LocalDate today = LocalDate.now();
        double peak = 60;   // mindestens eine Stunde, damit kurze Tage klein aussehen
        for (int i = 0; i < DAYS; i++) peak = Math.max(peak, Stats.day(days, today.minusDays(i)));
        float line = paint.getFontSpacing(), w = getWidth() / (float) DAYS;
        float bottom = getHeight() - line, top = line;
        for (int i = 0; i < DAYS; i++) {
            LocalDate d = today.minusDays(DAYS - 1 - i);
            double m = Stats.day(days, d);
            float x = i * w, h = (float) ((bottom - top) * m / peak);
            g.drawRect(x + w * 0.18f, bottom - Math.max(h, 2), x + w * 0.82f, bottom, paint);
            if (m >= 1) {
                String label = m < 60 ? (int) m + "m"
                        : String.format(Locale.GERMAN, "%.1fh", m / 60).replace(",0h", "h");
                g.drawText(label, x + w / 2, bottom - h - paint.descent(), paint);
            }
            g.drawText(d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.GERMAN).substring(0, 2),
                    x + w / 2, getHeight() - paint.descent(), paint);
        }
    }
}
