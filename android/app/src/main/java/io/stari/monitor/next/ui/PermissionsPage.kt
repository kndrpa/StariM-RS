package io.stari.monitor.next.ui

import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.data.ConnectionStatus
import io.stari.monitor.next.data.MonitorState
import io.stari.monitor.next.diagnostics.HostStatus

@Composable
internal fun PermissionsPage(
    connection: ConnectionStatus,
    state: State<MonitorState>,
    preview: Boolean,
    onRetry: () -> Unit,
    onRestartSystemUi: () -> Unit,
) {
    val host by remember(state) { derivedStateOf(structuralEqualityPolicy()) { state.value.host } }
    val hostStatus = HostStatus.resolve(host, connection.connected, SystemClock.elapsedRealtime())
    LazyColumn(
        modifier = Modifier.appPageScroll(), contentPadding = preferenceListPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp), overscrollEffect = appOverscrollEffect(),
    ) {
        item {
            PreferenceGroup("权限") {
                arrow("Root", summary = connection.message, detail = if (connection.connected) "已连接" else null,
                    icon = Icons.Rounded.Refresh, enabled = !connection.connected && !connection.connecting,
                    onClick = onRetry)
                arrow("SystemUI", summary = if (preview) "应用内预览" else hostStatus.label,
                    icon = Icons.Rounded.Refresh, enabled = connection.connected && !preview,
                    onClick = onRestartSystemUi)
            }
        }
        item {
            Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
                Text("设备信息")
                Hint("${Build.MANUFACTURER} ${Build.MODEL}")
                Hint("Android ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}")
                Hint("StariM RS ${BuildConfig.VERSION_NAME}")
            }
        }
    }
}
