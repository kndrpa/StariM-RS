package io.stari.monitor.next.systemui

import io.stari.monitor.next.root.SystemUiIdentity

/** Used by the app and each SystemUI module generation. */
object ReloadContract {
    const val PROCESS = SystemUiIdentity.PACKAGE
    const val TOKEN = "io.stari.monitor.next.reloadToken"
    const val FIRST_RELOADABLE_BUILD = 104
}
