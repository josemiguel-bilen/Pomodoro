package app.minimalpomodoro;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;

/** Nur im Test-Build: adb shell am broadcast -n .../.DebugReceiver --ef focus 0.1 --es token x */
public final class DebugReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        SharedPreferences.Editor e = Store.prefs(c).edit();
        for (String k : new String[] {"focus", "short", "long"})
            if (i.hasExtra(k)) e.putFloat(k, i.getFloatExtra(k, 1));
        if (i.hasExtra("token")) e.putString("token", i.getStringExtra("token"));
        e.commit();
        if (i.hasExtra("api")) Sync.api = i.getStringExtra("api");
        if (i.hasExtra("sync")) Sync.start(c);
        // Texte und Positionen des schwebenden Fensters für e2e.py
        LinearLayout w = TimerService.currentWindow();
        JSONArray out = new JSONArray();
        for (int k = 0; w != null && k < w.getChildCount(); k++) {
            TextView t = (TextView) w.getChildAt(k);
            int[] at = new int[2];
            t.getLocationOnScreen(at);
            out.put(new JSONArray().put(t.getText().toString()).put(String.valueOf(t.getContentDescription()))
                    .put(at[0] + t.getWidth() / 2).put(at[1] + t.getHeight() / 2));
        }
        Store.write(c, "window.json", out.toString());
    }
}
