// Search follows the Miuix and Material search patterns in KernelSU Style UI Kit.
package io.stari.monitor.next.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExpandedFullScreenContainedSearchBar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.rememberContainedSearchBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.SearchBar as MiuixSearchBar
import top.yukonga.miuix.kmp.nav.gesture.WindowNavigationEventBridge

internal data class SettingsSearchEntry(val title: String, val terms: String, val open: () -> Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsSearch(entries: List<SettingsSearchEntry>) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        val state = rememberContainedSearchBarState()
        val query = rememberTextFieldState()
        val text = query.text.toString()
        val scope = rememberCoroutineScope()
        val expanded = state.currentValue != SearchBarValue.Collapsed || state.targetValue != SearchBarValue.Collapsed
        LaunchedEffect(expanded) {
            if (!expanded) query.setTextAndPlaceCursorAtEnd("")
        }
        fun close() {
            keyboard?.hide()
            focus.clearFocus()
            scope.launch { state.animateToCollapsed() }
        }
        val input: @Composable () -> Unit = {
            SearchBarDefaults.InputField(
                textFieldState = query,
                searchBarState = state,
                onSearch = { keyboard?.hide() },
                placeholder = { Text("搜索设置") },
                leadingIcon = {
                    if (expanded) IconButton(onClick = ::close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                    else Icon(Icons.Filled.Search, null)
                },
                trailingIcon = {
                    if (expanded && text.isNotEmpty()) {
                        IconButton(onClick = { query.setTextAndPlaceCursorAtEnd("") }) { Icon(Icons.Filled.Close, "清除") }
                    }
                },
            )
        }
        SearchBar(state = state, inputField = input, modifier = Modifier.fillMaxWidth())
        ExpandedFullScreenContainedSearchBar(
            state = state, inputField = input,
            colors = SearchBarDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            WindowNavigationEventBridge()
            SearchResults(text, entries, Modifier.padding(16.dp).navigationBarsPadding().imePadding(), ::close)
        }
    } else {
        var expanded by rememberSaveable { mutableStateOf(false) }
        var query by rememberSaveable { mutableStateOf("") }
        fun setExpanded(value: Boolean) {
            if (value && !expanded) query = ""
            expanded = value
            if (!value) {
                keyboard?.hide()
                focus.clearFocus()
            }
        }
        MiuixSearchBar(
            inputField = {
                InputField(query, { query = it }, { keyboard?.hide() }, expanded, ::setExpanded, label = "搜索设置")
            },
            expanded = expanded,
            onExpandedChange = ::setExpanded,
            outsideEndAction = { TextButton("取消", { setExpanded(false) }) },
        ) {
            SearchResults(query, entries, Modifier.padding(bottom = 10.dp)) { setExpanded(false) }
        }
    }
}

@Composable
private fun SearchResults(query: String, entries: List<SettingsSearchEntry>, modifier: Modifier, close: () -> Unit) {
    val words = query.trim().split(searchWordSeparator)
    val results = if (query.isBlank()) entries else entries.filter { entry ->
        words.all { entry.title.contains(it, ignoreCase = true) || entry.terms.contains(it, ignoreCase = true) }
    }
    Column(modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (results.isEmpty()) {
            Hint("没有找到匹配的设置")
        } else {
            PreferenceGroup {
                results.forEach { entry ->
                    arrow(entry.title) {
                        close()
                        entry.open()
                    }
                }
            }
        }
    }
}

private val searchWordSeparator = Regex("\\s+")
