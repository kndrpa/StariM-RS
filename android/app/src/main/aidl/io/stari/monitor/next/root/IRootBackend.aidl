package io.stari.monitor.next.root;
import android.os.ParcelFileDescriptor;
interface IRootBackend {
    int rootUid();
    int buildNumber();
    boolean openSession(in ParcelFileDescriptor stream);
    void diagnostics(in ParcelFileDescriptor output);
    boolean restartSystemUi();
}
