package io.stari.monitor.next.ui

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Copyright
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun AboutPage(onOpenLicenses: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        Modifier.size(68.dp).background(colors.surfaceContainerHigh, RoundedCornerShape(17.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(painterResource(R.drawable.ic_launcher_mark), null, Modifier.size(56.dp),
                            colorFilter = ColorFilter.tint(colors.onSurfaceContainerHigh))
                    }
                    Text(stringResource(R.string.app_name), Modifier.padding(top = 4.dp),
                        color = colors.onSurface, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
                    Text("v${BuildConfig.VERSION_NAME}", color = colors.onSurfaceContainerVariant, fontSize = 15.sp)
                    Text("团队 @Token至上", color = colors.onSurfaceContainerVariant, fontSize = 14.sp)
                }
            }
        }
        item {
            AboutTile("GitHub", Icons.Rounded.Code, summary = "kndrpa/StariM-RS") {
                try {
                    uriHandler.openUri("https://github.com/kndrpa/StariM-RS")
                } catch (_: IllegalArgumentException) {
                    Toast.makeText(context, "无法打开 GitHub 链接", Toast.LENGTH_SHORT).show()
                }
            }
        }
        item {
            AboutTile("酷安", Icons.Rounded.PersonOutline, summary = "纸梦Kndrpa") {
                try {
                    uriHandler.openUri("https://www.coolapk.com/u/33377402")
                } catch (_: IllegalArgumentException) {
                    Toast.makeText(context, "无法打开酷安链接", Toast.LENGTH_SHORT).show()
                }
            }
        }
        item { AboutTile("开源许可", Icons.Rounded.Copyright, onClick = onOpenLicenses) }
    }
}

@Composable
internal fun AboutTile(title: String, icon: ImageVector, summary: String? = null, onClick: (() -> Unit)? = null) {
    val colors = MiuixTheme.colorScheme
    val playClick = LocalClickSound.current
    val action = if (onClick == null) Modifier else Modifier.clickable(role = Role.Button) { playClick(); onClick() }
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().then(action).defaultMinSize(minHeight = 60.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(icon, null, Modifier.size(23.dp), tint = colors.onSurfaceContainerVariant)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                if (summary != null) Hint(summary)
            }
            if (onClick != null) Icon(Icons.Rounded.ChevronRight, null, Modifier.size(20.dp),
                tint = colors.onSurfaceContainerVariant)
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
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { AboutTile("项目许可证", Icons.Rounded.Copyright, "GPL-3.0-only", onOpenProjectLicense) }
        item { AboutTile("第三方许可全文与版权声明", Icons.Rounded.Copyright, onClick = onOpenNotices) }
        if (libraries.isNotEmpty()) {
            item {
                Text("第三方库", Modifier.padding(start = 4.dp, top = 8.dp),
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        items(libraries) { library -> LibraryLicenseTile(library) }
    }
}

@Composable
private fun LibraryLicenseTile(library: LibraryLicense) {
    val colors = MiuixTheme.colorScheme
    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(library.name, Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Text(library.version, color = colors.onSurfaceContainerVariant, fontSize = 13.sp)
            }
            library.owner?.let { Hint(it) }
            Text(library.license, Modifier.background(colors.surfaceContainerHigh, RoundedCornerShape(6.dp))
                .padding(horizontal = 7.dp, vertical = 3.dp), color = colors.onSurfaceContainerHigh, fontSize = 12.sp)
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
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(sections) { Text(it, fontSize = 13.sp) }
        }
    }
}
