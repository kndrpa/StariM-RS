package io.stari.monitor.next.root;
import org.junit.Test;
import static org.junit.Assert.*;

public class CallerPolicyTest {
    @Test public void acceptsOwnAppAcrossAndroidUsersAndResolvedSystemUi() {
        for (int host : new int[]{1000, 10042}) {
            assertTrue(CallerPolicy.allowed(10205, 10205, host));
            assertTrue(CallerPolicy.allowed(1010205, 10205, host));
            assertTrue(CallerPolicy.allowed(host, 10205, host));
            assertTrue(CallerPolicy.allowed(100000 + host, 10205, host));
            assertTrue(CallerPolicy.allowed(0, 10205, host));
        }
    }
    @Test public void rejectsOtherAppsShellAndInvalidIdentities() {
        for (int uid : new int[]{10206, 2000, -1, 1000})
            assertFalse(CallerPolicy.allowed(uid, 10205, 10042));
        assertFalse(CallerPolicy.allowed(0, -1, 10042));
    }
    @Test public void unresolvedSystemUiDoesNotGrantHostOrOtherSystemAccess() {
        for (int uid : new int[]{1000, 101000, 10042, 110042, 2000, -1}) {
            assertFalse(CallerPolicy.allowed(uid, 10205, -1));
            assertFalse(CallerPolicy.isSystemUi(uid, -1));
        }
        assertTrue(CallerPolicy.allowed(10205, 10205, -1));
        assertTrue(CallerPolicy.allowed(0, 10205, -1));
        assertFalse(CallerPolicy.isSystemUi(0, 0));
        assertFalse(CallerPolicy.isSystemUi(0, 1000));
        assertTrue(CallerPolicy.isSystemUi(110042, 10042));
    }
    @Test public void diagnosticEvidenceIsOnlyAvailableToOwnerOrRoot() {
        assertTrue(CallerPolicy.allowedDiagnostics(10205, 10205));
        assertTrue(CallerPolicy.allowedDiagnostics(1010205, 10205));
        assertTrue(CallerPolicy.allowedDiagnostics(0, 10205));
        for (int uid : new int[]{1000, 101000, 10042, 110042, 2000, 10206, -1})
            assertFalse(CallerPolicy.allowedDiagnostics(uid, 10205));
        assertFalse(CallerPolicy.allowedDiagnostics(0, -1));
    }
}
