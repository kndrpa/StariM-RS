package io.stari.monitor.next.root;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) return;
        PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                // Never request first-time authorization from a boot broadcast.
                RootBackendManager.restore(context);
            } catch (Exception error) { Log.w("StariNext", "Root startup: " + error.getMessage()); }
            finally { pending.finish(); }
        }, "Stari-Boot").start();
    }
}
