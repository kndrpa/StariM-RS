package io.stari.monitor.next.root;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import io.stari.monitor.next.diagnostics.DiagnosticLog;

/** Resolve the installed system package; OEM SystemUI need not share UID 1000. */
public final class SystemUiIdentity {
    public static final String PACKAGE = "com.android.systemui";
    private SystemUiIdentity() {}

    public static int resolve(Context context) {
        try {
            ApplicationInfo info = context.getPackageManager().getApplicationInfo(PACKAGE, 0);
            if (!PACKAGE.equals(info.packageName) || info.uid <= 0
                    || (info.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0)
                throw new SecurityException("SystemUI is not an installed system application");
            DiagnosticLog.event("identity", "SystemUI uid=" + info.uid + " flags=" + info.flags);
            return info.uid;
        } catch (PackageManager.NameNotFoundException | RuntimeException error) {
            DiagnosticLog.error("identity", "Cannot resolve installed SystemUI; host access denied", error);
            return -1;
        }
    }
}
