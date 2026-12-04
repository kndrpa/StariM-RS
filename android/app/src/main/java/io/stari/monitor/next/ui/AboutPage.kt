package io.stari.monitor.next.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Copyright
import androidx.compose.material.icons.rounded.Feedback
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal const val GITHUB_REPOSITORY_URL = "https://github.com/kndrpa/StariM-RS"

@Composable
internal fun AboutPage(model: MonitorViewModel, onOpenFeedback: () -> Unit, onOpenLicenses: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    val material = LocalAppUiStyle.current == AppUiStyle.MATERIAL
    val checkingUpdate by model.checkingUpdate.collectAsStateWithLifecycle()
    val showReleasePageFallback by model.showReleasePageFallback.collectAsStateWithLifecycle()
    LazyColumn(
        modifier = Modifier.appPageScroll(),
        contentPadding = preferenceListPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        overscrollEffect = appOverscrollEffect(),
    ) {
        item {
            Column(
                Modifier.fillMaxWidth().padding(vertical = if (material) 36.dp else 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    Modifier.size(80.dp).background(Color.White, RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(painterResource(R.drawable.ic_launcher_mark), null, Modifier.size(62.dp))
                }
                Text(stringResource(R.string.app_name), Modifier.padding(top = 6.dp),
                    fontSize = if (material) MaterialTheme.typography.headlineMedium.fontSize else 26.sp,
                    fontWeight = if (material) FontWeight.Medium else FontWeight.SemiBold)
                Text("v${BuildConfig.VERSION_NAME}", color = appSecondaryTextColor(), fontSize = 15.sp)
                Text("团队 @Token至上", color = appSecondaryTextColor(), fontSize = 14.sp)
            }
        }
        item {
            PreferenceGroup {
                arrow("检查更新", summary = if (checkingUpdate) "正在检查…" else "查看 GitHub 上的新版本",
                    icon = Icons.Rounded.Update, enabled = !checkingUpdate) { model.checkForUpdate(manual = true) }
                if (showReleasePageFallback) {
                    arrow("打开发布页", icon = Icons.Rounded.Update) {
                        try {
                            uriHandler.openUri(GITHUB_RELEASES_URL)
                        } catch (_: IllegalArgumentException) {
                            model.showError("无法打开 GitHub 发布页")
                        }
                    }
                }
                arrow("GitHub 仓库", summary = "kndrpa/StariM-RS", icon = Icons.Rounded.Code) {
                    try {
                        uriHandler.openUri(GITHUB_REPOSITORY_URL)
                    } catch (_: IllegalArgumentException) {
                        model.showError("无法打开 GitHub 链接")
                    }
                }
                arrow("GitHub 反馈", summary = "报告问题或提交建议", icon = Icons.Rounded.Feedback, onClick = onOpenFeedback)
                arrow("酷安", summary = "纸梦Kndrpa", icon = Icons.Rounded.PersonOutline) {
                    try {
                        uriHandler.openUri("https://www.coolapk.com/u/33377402")
                    } catch (_: IllegalArgumentException) {
                        model.showError("无法打开酷安链接")
                    }
                }
                arrow("开源许可", icon = Icons.Rounded.Copyright, onClick = onOpenLicenses)
            }
        }
    }
}

private const val NOTICES_FILE = "licenses/THIRD_PARTY_NOTICES.txt"

private data class LibraryLicense(val name: String, val owner: String?, val version: String, val license: String)

private val androidLicense = Regex("""([^:\s]+):([^:\s]+):([^\s]+)\s+\[(.+)]""")
private val rustLicense = Regex("""(\S+) v(\S+)\s+\[(.+)]""")

@Composable
internal fun LicenseListPage(onOpenProjectLicense: () -> Unit, onOpenNotices: () -> Unit) {
    val assets = LocalContext.current.assets
    val libraries by produceState(emptyList(), assets) {
        value = withContext(Dispatchers.IO) {
            assets.open(NOTICES_FILE).bufferedReader().useLines { lines ->
                lines.mapNotNull { line ->
                    androidLicense.matchEntire(line)?.let {
                        val (group, name, version, license) = it.destructured
                        LibraryLicense(name, group, version, license)
                    } ?: rustLicense.matchEntire(line)?.let {
                        val (name, version, license) = it.destructured
                        LibraryLicense(name, null, version, license)
                    }
                }.toList()
            }
        }
    }
    LazyColumn(
        modifier = Modifier.appPageScroll(), contentPadding = preferenceListPadding(),
        verticalArrangement = Arrangement.spacedBy(8.dp), overscrollEffect = appOverscrollEffect(),
    ) {
        item {
            PreferenceGroup {
                arrow("项目许可证", summary = "GPL-3.0-only", icon = Icons.Rounded.Copyright,
                    onClick = onOpenProjectLicense)
                arrow("KernelSU Style UI Kit", summary = "chenaizhang · GPL-3.0",
                    icon = Icons.Rounded.Code, onClick = onOpenNotices)
                arrow("第三方许可全文与版权声明", icon = Icons.AutoMirrored.Rounded.Article, onClick = onOpenNotices)
            }
        }
        if (libraries.isNotEmpty()) {
            item {
                Text("第三方库", Modifier.padding(start = 16.dp, top = 8.dp), fontSize = 13.sp,
                    color = appSecondaryTextColor())
            }
        }
        items(libraries) { library -> LibraryLicenseTile(library) }
    }
}

@Composable
private fun LibraryLicenseTile(library: LibraryLicense) {
    val chipColor = if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) MaterialTheme.colorScheme.surfaceContainerHighest
        else MiuixTheme.colorScheme.surfaceContainerHighest
    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(library.name, Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Text(library.version, color = appSecondaryTextColor(), fontSize = 13.sp)
            }
            library.owner?.let { Hint(it) }
            Text(library.license, Modifier.background(chipColor, RoundedCornerShape(6.dp))
                .padding(horizontal = 7.dp, vertical = 3.dp), fontSize = 12.sp)
        }
    }
}

@Composable
internal fun LicenseTextPage(thirdParty: Boolean) {
    val assets = LocalContext.current.assets
    val file = if (thirdParty) NOTICES_FILE else "licenses/STARI-GPL-3.0.txt"
    val sections by produceState(emptyList(), assets, file) {
        value = withContext(Dispatchers.IO) {
            assets.open(file).bufferedReader().use { reader ->
                reader.readText().split(Regex("\\r?\\n[ \\t]*\\r?\\n")).mapNotNull { block ->
                    block.trim().takeIf(String::isNotEmpty)?.let {
                        if (thirdParty) it else it.lineSequence().joinToString(" ") { line -> line.trim() }
                    }
                }
            }
        }
    }
    SelectionContainer {
        LazyColumn(
            modifier = Modifier.appPageScroll(),
            contentPadding = appListPadding(16.dp, 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            overscrollEffect = appOverscrollEffect(),
        ) {
            items(sections) { Text(it, fontSize = 13.sp, lineHeight = 20.sp) }
        }
    }
}
