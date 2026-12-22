package dev.openf3.app.service;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import dev.openf3.app.data.Prefs;

/**
 * Restarts the background BLE watcher after device reboot when auto-connect is enabled.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        Prefs prefs = new Prefs(context);
        if (prefs.isAutoConnect() && !prefs.getMac().isEmpty()) {
            ScooterService.sendAction(context, ScooterService.ACTION_START);
        }
    }
}
