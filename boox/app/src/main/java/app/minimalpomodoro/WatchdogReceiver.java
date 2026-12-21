package app.minimalpomodoro;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Wächter: Hat das System den Dienst oder das Fenster beseitigt, kommt beides zurück. */
public final class WatchdogReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        TimerService.check(c);
    }
}
