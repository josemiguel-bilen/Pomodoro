package app.minimalpomodoro;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Nach Geräteneustart oder App-Update sind Wecker gelöscht und müssen neu gestellt werden. */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (Engine.timing(c) && !Engine.finishIfDue(c)) Engine.apply(c);
    }
}
