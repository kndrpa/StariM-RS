package io.stari.monitor.next.root

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.diagnostics.DiagnosticLog

/** Shares the Root Binder handle. Telemetry uses the session socket. */
class BackendProvider : ContentProvider() {
    private var systemUiUid = -1

    override fun onCreate(): Boolean {
        systemUiUid = SystemUiIdentity.resolve(requireNotNull(context))
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val caller = Binder.getCallingUid()
        val ownerUid = Process.myUid()
        if (!CallerPolicy.allowed(caller, ownerUid, systemUiUid)) {
            val detail = "Provider caller denied uid=$caller owner_uid=$ownerUid systemui_uid=$systemUiUid"
            DiagnosticLog.event("identity", detail)
            throw SecurityException(detail)
        }
        require(method == "backend") { "Unknown method" }
        return Bundle().apply {
            try {
                putBinder("backend", RootBackendManager.connect(requireNotNull(context), false).asBinder())
            } catch (error: Exception) {
                putString("error", error.message)
            }
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    companion object {
        const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.backend"
    }
}
