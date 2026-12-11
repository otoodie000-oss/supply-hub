package com.supplyhub.volumebooster;

import android.app.Application;

/** Starts the crash recorder before anything else runs, for the screen and the boost service alike. */
public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        CrashLog.install(this);
    }
}
