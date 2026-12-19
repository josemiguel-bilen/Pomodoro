package app.minimalpomodoro;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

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
    }
}
