package io.stari.monitor.next.root;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import io.stari.monitor.next.BuildConfig;
import io.stari.monitor.next.diagnostics.DiagnosticLog;

/** Shares the root Binder handle only; telemetry never passes through this provider. */
public final class BackendProvider extends ContentProvider {
    public static final String AUTHORITY = BuildConfig.APPLICATION_ID + ".backend";
    private int systemUiUid = -1;
    @Override public boolean onCreate() {
        systemUiUid = SystemUiIdentity.resolve(getContext());
        return true;
    }
    @Override public Bundle call(String method, String arg, Bundle extras) {
        int uid = Binder.getCallingUid();
        if (!CallerPolicy.allowed(uid, Process.myUid(), systemUiUid)) {
            String detail = "Provider caller denied uid=" + uid + " owner_uid=" + Process.myUid() + " systemui_uid=" + systemUiUid;
            DiagnosticLog.event("identity", detail);
            throw new SecurityException(detail);
        }
        Bundle result = new Bundle();
        if (!"backend".equals(method)) throw new IllegalArgumentException("Unknown method");
        try { result.putBinder("backend", RootBackendManager.connect(getContext(), false).asBinder()); }
        catch (Exception error) { result.putString("error", error.getMessage()); }
        return result;
    }
    @Override public Cursor query(Uri uri, String[] p, String s, String[] a, String sort) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String s, String[] a) { throw new UnsupportedOperationException(); }
}
