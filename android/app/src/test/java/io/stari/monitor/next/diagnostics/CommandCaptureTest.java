package io.stari.monitor.next.diagnostics;

import java.io.File;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class CommandCaptureTest {
    @Test public void frameworkLogKeepsOwnLoadFailureAndStackOnly() {
        String result = CommandCapture.filterFrameworkLog("""
                11-06 13:00:00.000 1000 1001 E LSPosed-Bridge: Failed to load io.stari.monitor.next
                11-06 13:00:00.001 1000 1001 E LSPosed-Bridge: java.lang.NoClassDefFoundError: SomeClass
                11-06 13:00:00.002 1000 1001 E LSPosed-Bridge: \tat framework.Loader.load(Loader.java:1)
                11-06 13:00:00.003 1000 1001 E LSPosed-Bridge: Other module: private-marker
                11-06 13:00:00.004 1000 1001 E LSPosed-Bridge: \tat private.app.secret(Secret.java:1)
                11-06 13:00:00.005 2000 2001 E AndroidRuntime: Unrelated crash
                """);
        assertTrue(result.contains("io.stari.monitor.next"));
        assertTrue(result.contains("NoClassDefFoundError"));
        assertTrue(result.contains("framework.Loader"));
        assertFalse(result.contains("private"));
        assertFalse(result.contains("Unrelated"));
    }
    private List<String> child(String action) throws Exception {
        String java = new File(System.getProperty("java.home"), "bin/java" + (File.separatorChar == '\\' ? ".exe" : "")).getPath();
        String classes = new File(Child.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath();
        return List.of(java, "-cp", classes, Child.class.getName(), action);
    }
    @Test public void capturesToolFailureAndBoundsOutput() throws Exception {
        String result = CommandCapture.run(child("flood"), 1024, 5000);
        assertTrue(result, result.contains("truncated=true"));
        assertEquals(1024, result.substring(result.indexOf("\n", result.indexOf("truncated=")) + 1).length());
    }
    @Test public void hungCommandHasDeadline() throws Exception {
        long start = System.nanoTime();
        String result = CommandCapture.run(child("hang"), 1024, 200);
        assertTrue(result, result.contains("exit=timeout"));
        assertTrue("Command did not stop", System.nanoTime() - start < 8_000_000_000L);
    }
    public static class Child {
        public static void main(String[] args) throws Exception {
            if (args[0].equals("hang")) Thread.sleep(30000);
            else { System.out.print("x".repeat(100000)); System.out.flush(); }
        }
    }
}
