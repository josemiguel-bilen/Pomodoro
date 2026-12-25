package app.minimalpomodoro;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.service.notification.NotificationListenerService;

/**
 * Rückkehr nach „Stopp erzwingen“. Das Boox stoppt Apps im Hintergrund so, dass auch ihre Wecker
 * gelöscht sind; aus eigener Kraft kommt eine App danach nicht wieder. Dienste mit
 * Benachrichtigungszugriff verbindet Android dagegen nach etwa 10 Sekunden selbst neu.
 *
 * Nur dafür ist dieser Dienst da: Er wertet keine Benachrichtigung aus, und ab Android 12
 * bekommt er laut Manifest auch keine zugestellt.
 */
public final class KeepAlive extends NotificationListenerService {
    static ComponentName name(Context c) {
        return new ComponentName(c, KeepAlive.class);
    }

    static boolean allowed(Context c) {
        return c.getSystemService(NotificationManager.class).isNotificationListenerAccessGranted(name(c));
    }

    @Override
    public void onListenerConnected() {
        Diag.log(this, "Schutz verbunden");
        // Wecker neu stellen, Dienst und Fenster zurückholen
        if (!Engine.finishIfDue(this)) Engine.apply(this);
    }
}
