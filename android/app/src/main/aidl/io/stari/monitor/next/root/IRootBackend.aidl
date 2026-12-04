package io.stari.monitor.next.root;
import android.os.ParcelFileDescriptor;
import io.stari.monitor.next.root.ITaskFpsListener;
interface IRootBackend {
    int rootUid();
    int buildNumber();
    boolean openSession(in ParcelFileDescriptor stream);
    void diagnostics(in ParcelFileDescriptor output);
    boolean restartSystemUi();
    void diagnosticTimeline(in ParcelFileDescriptor output, boolean detailed, long incidentAt);
    void startTaskFps(int taskId, ITaskFpsListener listener);
    void stopTaskFps(ITaskFpsListener listener);
    void diagnosticFpsCapture(in ParcelFileDescriptor output, long startedBoottimeMs);
}
