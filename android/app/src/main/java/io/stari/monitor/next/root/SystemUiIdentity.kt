package io.stari.monitor.next.root

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import io.stari.monitor.next.diagnostics.DiagnosticLog

/** Resolve the installed system package. OEM SystemUI may use a different UID. */
object SystemUiIdentity {
    const val PACKAGE = "com.android.systemui"

    @JvmStatic
    fun resolve(context: Context): Int {
        try {
            val info = context.packageManager.getApplicationInfo(PACKAGE, PackageManager.ApplicationInfoFlags.of(0))
            val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
            check(info.packageName == PACKAGE && info.uid > 0 && (info.flags and systemFlags) != 0) {
                "SystemUI is not an installed system application"
            }
            DiagnosticLog.event("identity", "SystemUI uid=${info.uid} flags=${info.flags}")
            return info.uid
        } catch (error: PackageManager.NameNotFoundException) {
            return unresolved(error)
        } catch (error: RuntimeException) {
            return unresolved(error)
        }
    }

    private fun unresolved(error: Exception): Int {
        DiagnosticLog.error("identity", "Cannot resolve installed SystemUI; host access denied", error)
        return -1
    }
}
