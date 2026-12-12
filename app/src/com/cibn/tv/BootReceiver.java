package com.cibn.tv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Re-enables the accessibility service after boot. Only works when the app holds
 * WRITE_SECURE_SETTINGS, i.e. after it is installed under /system/priv-app.
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context c, Intent i) {
        String a = (i == null) ? "?" : i.getAction();
        android.util.Log.i("TVMouse", "boot rx " + a);
        try {
            boolean ok = MouseSwitch.sync(c);
            android.util.Log.i("TVMouse", "boot sync ok=" + ok + " on=" + MouseSwitch.isOn(c));
        } catch (Throwable t) {
            android.util.Log.w("TVMouse", "boot sync failed: " + t);
        }
    }
}
