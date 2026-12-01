package io.stari.monitor.next.systemui;

/** Shared by the app and each SystemUI module generation. */
public final class ReloadContract {
    public static final String PROCESS = "com.android.systemui";
    public static final String TOKEN = "io.stari.monitor.next.reloadToken";
    public static final int FIRST_RELOADABLE_BUILD = 104;

    private ReloadContract() {}
}
