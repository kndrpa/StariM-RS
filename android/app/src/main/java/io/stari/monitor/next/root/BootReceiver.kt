package io.stari.monitor.next.root

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Unit
            else -> return
        }
        val pending = goAsync()
        try {
            Thread({
                try {
                    // Only restore previously granted access.
                    RootBackendManager.restore(context)
                } catch (error: Exception) {
                    Log.w("StariNext", "Root startup: ${error.message}")
                } finally {
                    pending.finish()
                }
            }, "Stari-Boot").start()
        } catch (error: RuntimeException) {
            pending.finish()
            throw error
        }
    }
}
