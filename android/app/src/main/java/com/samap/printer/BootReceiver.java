package com.samap.printer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Starts the printing service again after the phone restarts or the app is updated. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Prefs p = new Prefs(context);
        if (p.enabled() && p.configured()) {
            try {
                PrintService.start(context);
            } catch (RuntimeException e) {
                Status.log("Could not start after reboot: " + e.getMessage());
            }
        }
    }
}
