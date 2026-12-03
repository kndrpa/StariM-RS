package io.stari.monitor.next.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseUpdateTest {
    @Test
    fun releaseNotesRenderMarkdownAndGitHubAlerts() {
        val html = releaseNotesHtml(
            """
            # StariM RS 2.0

            > [!IMPORTANT]
            > **请先备份设置。**

            - 下载 `StariM-RS.apk`，详见[发布页](https://github.com/kndrpa/StariM-RS/releases)。
            """.trimIndent(),
        )

        assertTrue(html.contains("<h1>StariM RS 2.0</h1>"))
        assertTrue(html.contains("markdown-alert-important"))
        assertTrue(html.contains(">重要</p>"))
        assertTrue(html.contains("<strong>请先备份设置。</strong>"))
        assertTrue(html.contains("<li>下载 <tt>StariM-RS.apk</tt>"))
        assertTrue(html.contains("""href="https://github.com/kndrpa/StariM-RS/releases""""))
        assertFalse(html.contains("[!IMPORTANT]"))
    }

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
