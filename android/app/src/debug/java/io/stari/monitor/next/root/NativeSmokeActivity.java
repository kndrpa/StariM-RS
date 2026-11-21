package io.stari.monitor.next.root;

import android.app.Activity;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import android.widget.TextView;

/** Debug-only non-root JNI/FD smoke test; never pretends to verify root access. */
public final class NativeSmokeActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        TextView text = new TextView(this);
        text.setText("JNI smoke test…"); setContentView(text);
        new Thread(() -> {
            String result;
            try {
                RustBackend.load();
                int code = RustBackend.nativeInitialize();
                if (code != 1) throw new IllegalStateException("Expected non-root rejection; got " + code);
                for (int i = 0; i < 32; i++) {
                    ParcelFileDescriptor[] pair = ParcelFileDescriptor.createSocketPair();
                    if (RustBackend.nativeOpen(pair[1].detachFd(), android.os.Process.myUid(), false))
                        throw new IllegalStateException("Uninitialized backend accepted FD");
                    pair[1].close();
                    try (var input = new ParcelFileDescriptor.AutoCloseInputStream(pair[0])) {
                        if (input.read() != -1) throw new IllegalStateException("Rejected FD was not closed");
                    }
                }
                result = "PASS: JNI loaded, root required, 32 rejected FDs closed";
            } catch (Throwable error) { result = "FAIL: " + error; }
            Log.i("StariSmoke", result);
            String value = result; runOnUiThread(() -> text.setText(value));
        }, "Stari-Smoke").start();
    }
}
