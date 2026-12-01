package io.stari.monitor.next.root;

oneway interface ITaskFpsListener {
    void onFps(float fps, long boottimeMs);
}
