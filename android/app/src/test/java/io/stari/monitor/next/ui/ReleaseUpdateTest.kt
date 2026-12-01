package io.stari.monitor.next.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseUpdateTest {
    @Test
    fun publishedVersionIsComparedNumerically() {
        assertTrue(isNewerRelease("v2.10.0", "2.9.99"))
        assertTrue(isNewerRelease("v2.0.0", "2.0.0-preview.23"))
        assertFalse(isNewerRelease("v1.1.0", "2.0.0-preview.23"))
        assertFalse(isNewerRelease("v2.0.0", "2.0.0"))
        assertFalse(isNewerRelease("v2.0.0-rc.1", "2.0.0"))
        assertFalse(isNewerRelease("dev", "2.0.0"))
    }

    @Test
    fun prereleasesAreComparedByVersionAndSuffix() {
        assertTrue(isNewerRelease("v2.1.0-preview.1", "2.0.0"))
        assertTrue(isNewerRelease("v2.0.0-rc.1", "2.0.0-preview.40"))
        assertTrue(isNewerRelease("v2.0.0-rc.10", "2.0.0-rc.2"))
        assertTrue(isNewerRelease("v2.0.0", "2.0.0-rc.10"))
        assertFalse(isNewerRelease("v2.0.0-rc.1", "2.0.0-rc.1"))
        assertFalse(isNewerRelease("v2.0.0-preview.40", "2.0.0-rc.1"))
        assertFalse(isNewerRelease("v2.0.0+build.2", "2.0.0+build.1"))
    }
}
