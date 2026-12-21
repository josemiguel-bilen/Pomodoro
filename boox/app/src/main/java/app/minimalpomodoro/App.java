package app.minimalpomodoro;

import android.app.Application;

/** Läuft bei jedem Prozessstart zuerst, auch wenn nur ein Wecker die App weckt. */
public final class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        Diag.processStarted(this);
    }
}
