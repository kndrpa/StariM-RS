package io.stari.monitor.next.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Update
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import io.stari.monitor.next.BuildConfig
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import org.json.JSONArray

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
internal fun ReleaseUpdateCard(update: ReleaseUpdate?, onError: (String) -> Unit) {
    var displayed by rememberSaveable { mutableStateOf<String?>(null) }
    AnimatedContent(
        targetState = update,
        transitionSpec = { (fadeIn() + expandVertically()).togetherWith(shrinkVertically() + fadeOut()) },
        label = "Release update",
    ) { release ->
        if (release != null) PreferenceGroup {
            arrow("发现新版本", summary = release.tag, icon = Icons.Rounded.Update) { displayed = release.tag }
        }
    }
    ReleaseUpdateDialog(update?.takeIf { displayed == it.tag }, { displayed = null }, onError)
}

@Composable
internal fun ReleaseUpdateDialog(update: ReleaseUpdate?, onDismiss: () -> Unit, onError: (String) -> Unit) {
    val uriHandler = LocalUriHandler.current
    WindowDialog(
        show = update != null,
        title = "版本更新",
        summary = update?.tag,
        onDismissRequest = onDismiss,
        confirmText = "查看发布页",
        onConfirm = {
            onDismiss()
            if (update != null) try {
                uriHandler.openUri(update.url)
            } catch (_: IllegalArgumentException) {
                onError("无法打开 GitHub 发布页")
            }
        },
        content = update?.notes?.trim()?.takeIf(String::isNotEmpty)?.let { notes ->
            { Text(notes, Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) }
        },
    )
}
