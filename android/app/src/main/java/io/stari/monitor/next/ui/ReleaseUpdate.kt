package io.stari.monitor.next.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.stari.monitor.next.BuildConfig
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import org.commonmark.ext.gfm.alerts.AlertsExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.json.JSONArray
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal const val CHECK_UPDATES_PREF = "check_updates"

internal data class ReleaseUpdate(val tag: String, val notes: String) {
    val url get() = "$GITHUB_REPOSITORY_URL/releases/tag/$tag"
}

private val releaseTag = Regex(
    """v?(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?""",
)

internal fun isNewerRelease(tag: String, current: String): Boolean {
    val candidate = releaseTag.matchEntire(tag) ?: return false
    val installed = releaseTag.matchEntire(current) ?: return false
    for (part in 1..3) {
        val comparison = compareNumbers(candidate.groupValues[part], installed.groupValues[part])
        if (comparison != 0) return comparison > 0
    }
    val remote = candidate.groupValues[4]
    val local = installed.groupValues[4]
    if (remote == local) return false
    if (remote.isEmpty() || local.isEmpty()) return remote.isEmpty()
    val remoteParts = remote.split('.')
    val localParts = local.split('.')
    for ((left, right) in remoteParts.zip(localParts)) {
        val leftNumeric = left.all { it in '0'..'9' }
        val rightNumeric = right.all { it in '0'..'9' }
        val comparison = when {
            leftNumeric && rightNumeric -> compareNumbers(left, right)
            leftNumeric != rightNumeric -> if (leftNumeric) -1 else 1
            else -> left.compareTo(right)
        }
        if (comparison != 0) return comparison > 0
    }
    return remoteParts.size > localParts.size
}

private fun compareNumbers(left: String, right: String): Int {
    val a = left.trimStart('0')
    val b = right.trimStart('0')
    val length = a.length.compareTo(b.length)
    return if (length == 0) a.compareTo(b) else length
}

internal fun readReleaseUpdate(): ReleaseUpdate? {
    val repository = GITHUB_REPOSITORY_URL.removePrefix("https://github.com/")
    var newest: ReleaseUpdate? = null
    var page = 1
    do {
        val endpoint = "https://api.github.com/repos/$repository/releases?per_page=100&page=$page"
        val connection = URI(endpoint).toURL().openConnection() as HttpURLConnection
        val hasNext: Boolean
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) throw IOException("GitHub Releases returned HTTP $status")
            val releases = connection.inputStream.bufferedReader().use { JSONArray(it.readText()) }
            for (index in 0 until releases.length()) {
                val release = releases.getJSONObject(index)
                if (release.optBoolean("draft")) continue
                val tag = release.getString("tag_name")
                if (isNewerRelease(tag, newest?.tag ?: BuildConfig.VERSION_NAME)) {
                    newest = ReleaseUpdate(tag, if (release.isNull("body")) "" else release.optString("body"))
                }
            }
            hasNext = connection.getHeaderField("Link")?.contains("rel=\"next\"") == true
        } finally {
            connection.disconnect()
        }
        page++
    } while (hasNext)
    return newest
}

@Composable
internal fun ReleaseUpdateDialog(update: ReleaseUpdate?, onDismiss: () -> Unit, onError: (String) -> Unit) {
    val uriHandler = LocalUriHandler.current
    val openLink: (String) -> Unit = { link ->
        try {
            val url = URI.create(update?.url ?: GITHUB_REPOSITORY_URL).resolve(link)
            when (url.scheme?.lowercase()) {
                "https", "http", "mailto" -> uriHandler.openUri(url.toString())
                else -> onError("无法打开链接")
            }
        } catch (_: IllegalArgumentException) {
            onError("无法打开链接")
        }
    }
    WindowDialog(
        show = update != null,
        title = "发现新版本",
        summary = update?.tag,
        onDismissRequest = onDismiss,
        dismissText = "稍后",
        confirmText = "查看发布页",
        onConfirm = {
            onDismiss()
            update?.let { openLink(it.url) }
        },
        content = update?.notes?.takeIf(String::isNotBlank)?.let { notes ->
            { ReleaseNotes(notes, openLink) }
        },
    )
}

private val releaseNotesExtensions = listOf(
    AlertsExtension.builder()
        .addCustomType("NOTE", "说明")
        .addCustomType("TIP", "提示")
        .addCustomType("IMPORTANT", "重要")
        .addCustomType("WARNING", "警告")
        .addCustomType("CAUTION", "注意")
        .build(),
)
private val releaseNotesParser = Parser.builder().extensions(releaseNotesExtensions).build()
private val releaseNotesRenderer = HtmlRenderer.builder().extensions(releaseNotesExtensions)
    .escapeHtml(true).sanitizeUrls(true).build()
private val htmlCodeTag = Regex("""<code(?: class="[^"]*")?>""")

internal fun releaseNotesHtml(notes: String): String =
    releaseNotesRenderer.render(releaseNotesParser.parse(notes))
        .replace(htmlCodeTag, "<tt>")
        .replace("</code>", "</tt>")

@Composable
private fun ReleaseNotes(notes: String, openLink: (String) -> Unit) {
    val material = LocalAppUiStyle.current == AppUiStyle.MATERIAL
    val style = if (material) MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface)
        else MiuixTheme.textStyles.body2.copy(color = MiuixTheme.colorScheme.onSurface)
    val linkColor = if (material) MaterialTheme.colorScheme.primary else MiuixTheme.colorScheme.primary
    val html = remember(notes) { releaseNotesHtml(notes) }
    val currentOpenLink = rememberUpdatedState(openLink)
    val text = remember(html, linkColor) {
        AnnotatedString.fromHtml(
            html,
            TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
        ) { link ->
            val url = (link as? LinkAnnotation.Url)?.url
            if (!url.isNullOrBlank()) currentOpenLink.value(url)
        }
    }
    BasicText(text, Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()), style)
}
