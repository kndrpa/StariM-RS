package io.stari.monitor.next.root;

public final class CallerPolicy {
    private CallerPolicy() {}
    public static boolean isSystemUi(int caller, int systemUi) {
        return caller > 0 && systemUi > 0 && caller % 100000 == systemUi % 100000;
    }
    public static boolean allowed(int caller, int owner, int systemUi) {
        return caller >= 0 && owner >= 0 && (caller == 0 || isSystemUi(caller, systemUi)
                || caller % 100000 == owner % 100000);
    }
    public static boolean allowedDiagnostics(int caller, int owner) {
        return caller >= 0 && owner >= 0 && (caller == 0 || caller % 100000 == owner % 100000);
    }
}
