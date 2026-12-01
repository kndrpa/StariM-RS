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
                11-06 13:00:00.006 1000 1001 E LSPosed-Bridge: Other app io.stari.monitor.rs.unrelated
                """);
        assertTrue(result.contains("io.stari.monitor.next"));
        assertTrue(result.contains("NoClassDefFoundError"));
        assertTrue(result.contains("framework.Loader"));
        assertFalse(result.contains("private"));
        assertFalse(result.contains("Unrelated"));
        assertFalse(result.contains("unrelated"));
    }

    private List<String> child(String action) throws Exception {
        String java = new File(System.getProperty("java.home"), "bin/java" + (File.separatorChar == '\\' ? ".exe" : "")).getPath();
        String classes = new File(Child.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath();
        return List.of(java, "-cp", classes, Child.class.getName(), action);
    }

    @Test public void capturesErrorAndExitCodeSeparatelyFromOutput() throws Exception {
        CommandResult result = CommandCapture.capture(child("error"), 1024, 5000);
        assertTrue(result.getStarted());
        assertTrue(result.getComplete());
        assertFalse(result.getSuccessful());
        assertEquals(Integer.valueOf(7), result.getExitCode());
        assertEquals("stdout-marker", result.getStdout().getText());
        assertEquals("stderr-marker", result.getStderr().getText());
        assertTrue(result.renderLog().contains("status=failed"));
    }

    @Test public void drainsBothStreamsAfterTheirLimits() throws Exception {
        CommandResult result = CommandCapture.capture(child("flood"), 1024, 5000);
        assertEquals(CommandCompletion.EXITED, result.getCompletion());
        assertEquals(Integer.valueOf(0), result.getExitCode());
        assertFalse(result.getComplete());
        assertTrue(result.getStdout().getTruncated());
        assertTrue(result.getStderr().getTruncated());
        assertEquals(1024, result.getStdout().getBytes());
        assertEquals(1024, result.getStderr().getBytes());
        assertTrue(result.renderLog().contains("status=partial"));
    }

    @Test public void hungCommandHasDeadline() throws Exception {
        long start = System.nanoTime();
        CommandResult result = CommandCapture.capture(child("hang"), 1024, 1500);
        assertEquals(CommandCompletion.TIMED_OUT, result.getCompletion());
        assertEquals("before-timeout", result.getStdout().getText());
        assertTrue("Command did not stop", System.nanoTime() - start < 8_000_000_000L);
    }

    @Test public void outputExactlyAtLimitIsComplete() throws Exception {
        CommandResult result = CommandCapture.capture(child("exact"), 1024, 5000);
        assertTrue(result.getSuccessful());
        assertEquals("x".repeat(1024), result.getStdout().getText());
    }

    @Test public void emptySuccessDoesNotLookLikeLaunchFailure() throws Exception {
        CommandResult empty = CommandCapture.capture(child("empty"), 1024, 5000);
        assertTrue(empty.getSuccessful());
        assertTrue(empty.renderLog().contains("status=no_matches"));

        File missing = new File(System.getProperty("java.home"), "bin/missing-command-stari");
        CommandResult failed = CommandCapture.capture(List.of(missing.getPath()), 1024, 5000);
        assertEquals(CommandCompletion.START_FAILED, failed.getCompletion());
        assertFalse(failed.getStarted());
        assertNotNull(failed.getStartError());
        assertTrue(failed.renderLog().contains("status=start_failed"));
    }

    public static class Child {
        public static void main(String[] args) throws Exception {
            switch (args[0]) {
                case "hang" -> {
                    System.out.print("before-timeout");
                    System.out.flush();
                    Thread.sleep(30000);
                }
                case "error" -> {
                    System.out.print("stdout-marker");
                    System.err.print("stderr-marker");
                    System.exit(7);
                }
                case "flood" -> {
                    System.out.print("x".repeat(100000));
                    System.err.print("y".repeat(100000));
                }
                case "exact" -> System.out.print("x".repeat(1024));
                case "empty" -> { }
                default -> throw new IllegalArgumentException(args[0]);
            }
        }
    }
}
