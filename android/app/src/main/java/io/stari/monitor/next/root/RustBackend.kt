package io.stari.monitor.next.root

/** Loads the backend in the independent Root service process. */
object RustBackend {
    @JvmStatic fun load() = System.loadLibrary("stari_backend")

    @JvmStatic external fun nativeInitialize(): Int

    // Native takes ownership of the FD even on failure. The service supplies the authenticated UID.
    @JvmStatic external fun nativeOpen(fd: Int, uid: Int, systemUi: Boolean): Boolean
    @JvmStatic external fun nativeExportTimeline(fd: Int, user: Int, detailed: Boolean, incidentAt: Long): Boolean
    @JvmStatic external fun nativeExportFpsCapture(fd: Int, user: Int, startedBoottimeMs: Long): Boolean
    // Borrows the output FD synchronously. This does not require nativeInitialize().
    @JvmStatic external fun nativeDiagnosticNodes(fd: Int, deadlineMs: Long): Boolean
}
