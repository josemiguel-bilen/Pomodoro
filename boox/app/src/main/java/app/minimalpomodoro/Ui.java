package app.minimalpomodoro;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Bausteine für E-Ink: nur Schwarz und Weiß, klare Ränder, keine Effekte beim Antippen. */
final class Ui {
    private Ui() {}

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable box(Context c, int fill, int border, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setStroke(dp(c, 2), border);
        d.setCornerRadius(dp(c, radius));
        return d;
    }

    static TextView text(Context c, String s, float sp, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(Color.BLACK);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    /** Knopf; inverse = auf schwarzem Grund. */
    static TextView button(Context c, String s, float sp, boolean primary, boolean inverse, Runnable action) {
        TextView b = text(c, s, sp, true);
        int ink = inverse ? Color.WHITE : Color.BLACK, paper = inverse ? Color.BLACK : Color.WHITE;
        b.setTextColor(primary ? paper : ink);
        b.setBackground(box(c, primary ? ink : paper, ink, sp * 1.6f));
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(c, 48));
        b.setMinWidth(dp(c, 48));
        b.setPadding(dp(c, sp), dp(c, sp / 3), dp(c, sp), dp(c, sp / 3));
        b.setSingleLine(true);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    /** Einzeilig; wird bei wenig Platz kleiner statt umzubrechen. Braucht eine feste Höhe. */
    static TextView fit(TextView t, int minSp, int maxSp) {
        t.setSingleLine(true);
        t.setAutoSizeTextTypeUniformWithConfiguration(minSp, maxSp, 1, TypedValue.COMPLEX_UNIT_SP);
        return t;
    }

    static LinearLayout row(Context c) {
        LinearLayout r = new LinearLayout(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    static LinearLayout.LayoutParams wrap(Context c, float left, float top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.leftMargin = dp(c, left);
        p.topMargin = dp(c, top);
        return p;
    }

    /** "25" oder "2.5" */
    static String num(double v) {
        return v == Math.rint(v) ? Long.toString((long) v) : Double.toString(Math.round(v * 100) / 100.0);
    }
}
