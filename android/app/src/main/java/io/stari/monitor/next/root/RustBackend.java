package io.stari.monitor.next.root;

/** Loaded only in the independent root service process. */
public final class RustBackend {
    private RustBackend() {}
    public static void load() { System.loadLibrary("stari_backend"); }
    public static native int nativeInitialize();
    // Always consumes fd, including rejected sessions.
    // systemUi is computed by the Root service from PackageManager + Binder UID,
    // never taken from the client request or Hello name.
    public static native boolean nativeOpen(int fd, int uid, boolean systemUi);
}
