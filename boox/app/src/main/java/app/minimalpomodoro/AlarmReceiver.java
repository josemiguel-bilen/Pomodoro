package app.minimalpomodoro;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Der Wecker am Ende von Pomodoro oder Pause. */
public final class AlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        Engine.finishIfDue(c);
    }
}
