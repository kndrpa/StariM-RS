package io.stari.monitor.next.ui

import com.mikepenz.markdown.model.MarkdownAlertType
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.utils.findAlertType
import java.net.SocketTimeoutException
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseUpdateTest {
    @Test
    fun releaseNotesAreParsedWithTablesAndAlerts() {
        val update = ReleaseUpdate(
            "v2.0.2",
            """
            # StariM RS 2.0

            > [!IMPORTANT]
            > **请先备份设置。**

            | 项目 | 变动 |
            | --- | --- |
            | 帧率 | 诊断记录 |
            """.trimIndent(),
        ).prepareNotes()
        val parsed = update.parsedNotes as State.Success
        assertTrue(parsed.node.children.any { it.type == GFMElementTypes.TABLE })
        val alert = parsed.node.children.single { it.type == GFMElementTypes.ALERT }
        assertEquals(MarkdownAlertType.IMPORTANT, alert.findAlertType(parsed.content))
        assertNull(ReleaseUpdate("v2.0.2", " ").prepareNotes().parsedNotes)
    }

    @Test
    fun inlineLinksCannotRedefineUrlsOrReferenceLabels() {
        val parsed = parseReleaseNotes(
            """
            [发布页](<https://example.org/releases>)
            [https://example.org/releases](https://example.org/other)
            [查询](https://example.org/?a=1&amp;b=2)
            [手册][a\!b]
            www.example.org/help.
            [相对链接](www.example.org)

            [a\!b]: https://example.org/docs
            """.trimIndent(),
        ) as State.Success
        val links = parsed.referenceLinkHandler
        links.store("https://example.org/releases", "https://example.org/other")
        links.store("[a\\!b]", "https://example.org/other")
        assertEquals("", links.find("https://example.org/releases"))
        assertEquals(
            listOf(
                "https://example.org/releases",
                "https://example.org/other",
                "https://example.org/?a=1&b=2",
                "https://example.org/docs",
                "https://www.example.org/help",
                "www.example.org",
            ),
            parsed.node.children.filter { it.type == MarkdownElementTypes.PARAGRAPH }
                .flatMap { paragraph ->
                    paragraph.children.mapNotNull { releaseNoteLinkTarget(it, parsed.content, links) }
                },
        )
    }

    @Test
    fun updateErrorsDistinguishTimeoutAndRateLimit() {
        assertEquals("连接 GitHub 超时", updateFailureMessage(SocketTimeoutException()))
        assertEquals("GitHub 请求受限，请稍后重试", updateFailureMessage(ReleaseHttpException(403, true)))
        assertEquals("GitHub 检查失败（403）", updateFailureMessage(ReleaseHttpException(403, false)))
    }

    @Test
    fun publishedVersionIsComparedNumerically() {
        assertTrue(isNewerRelease("v2.0.2", "2.0.1"))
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
