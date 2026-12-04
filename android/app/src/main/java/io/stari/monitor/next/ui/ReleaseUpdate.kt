package io.stari.monitor.next.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalUriHandler
import com.mikepenz.markdown.model.State as MarkdownState
import io.stari.monitor.next.BuildConfig
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import org.json.JSONArray
import org.json.JSONException

internal const val CHECK_UPDATES_PREF = "check_updates"
internal const val GITHUB_RELEASES_URL = "$GITHUB_REPOSITORY_URL/releases"

internal data class ReleaseUpdate(val tag: String, val notes: String, val parsedNotes: MarkdownState? = null) {
    val url get() = "$GITHUB_RELEASES_URL/tag/$tag"

    fun prepareNotes(): ReleaseUpdate =
        if (notes.isBlank()) this else copy(parsedNotes = parseReleaseNotes(notes))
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

internal class ReleaseHttpException(val status: Int, val rateLimited: Boolean) :
    IOException("GitHub Releases returned HTTP $status")

internal fun updateFailureMessage(error: Exception): String = when (error) {
    is ReleaseHttpException -> when {
        error.rateLimited -> "GitHub 请求受限，请稍后重试"
        error.status in 500..599 -> "GitHub 暂时无法响应"
        else -> "GitHub 检查失败（${error.status}）"
    }
    is SocketTimeoutException -> "连接 GitHub 超时"
    is UnknownHostException, is ConnectException -> "无法连接 GitHub，请检查网络"
    is JSONException -> "无法读取 GitHub 的版本信息"
    else -> "检查更新失败，请稍后重试"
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
            if (status != HttpURLConnection.HTTP_OK) {
                val rateLimited = status == 429 || status == HttpURLConnection.HTTP_FORBIDDEN &&
                    (connection.getHeaderField("X-RateLimit-Remaining") == "0" ||
                        connection.getHeaderField("Retry-After") != null)
                throw ReleaseHttpException(status, rateLimited)
            }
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
    val openLink: (String) -> Unit = open@{ link ->
        if (link.isBlank()) return@open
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
        content = update?.parsedNotes?.let { notes ->
            { ReleaseNotes(notes, update.notes, openLink) }
        },
    )
}
