package io.stari.monitor.next.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.annotator.annotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.compose.LocalMarkdownAnnotator
import com.mikepenz.markdown.compose.MarkdownElement
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownAlert
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.MarkdownAlertType
import com.mikepenz.markdown.model.ReferenceLinkHandler
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.markdownAnnotator
import com.mikepenz.markdown.model.parseMarkdown
import com.mikepenz.markdown.utils.findAlertType
import com.mikepenz.markdown.utils.getUnescapedTextInNode
import com.mikepenz.markdown.utils.mapAutoLinkToType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.parser.LinkMap
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal fun parseReleaseNotes(notes: String): State {
    val parsed = parseMarkdown(notes, lookupLinks = false)
    if (parsed !is State.Success) return parsed
    val links = LinkMap.buildLinkMap(parsed.node, notes)
    return parsed.copy(referenceLinkHandler = object : ReferenceLinkHandler {
        // Inline links must keep their destination even when another link has that URL as its label.
        override fun store(label: String, destination: String?) = Unit

        override fun find(label: String): String =
            links.getLinkInfo(label)?.destination?.toString()?.fromHtmlLink().orEmpty()
    })
}

internal fun releaseNoteLinkTarget(node: ASTNode, content: String, links: ReferenceLinkHandler): String? =
    when (node.type) {
        MarkdownElementTypes.INLINE_LINK -> node.children.firstOrNull {
            it.type == MarkdownElementTypes.LINK_DESTINATION ||
                it.type == MarkdownTokenTypes.AUTOLINK || it.type == MarkdownElementTypes.AUTOLINK
        }?.let { LinkMap.normalizeDestination(it.getTextInNode(content), true).toString().fromHtmlLink() }
        MarkdownElementTypes.SHORT_REFERENCE_LINK, MarkdownElementTypes.FULL_REFERENCE_LINK ->
            node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_LABEL }
                ?.let { links.find(it.getTextInNode(content).toString()) }?.takeIf(String::isNotEmpty)
        GFMTokenTypes.GFM_AUTOLINK -> node.getUnescapedTextInNode(content)
            .takeIf { node.parent?.type != MarkdownElementTypes.LINK_TEXT && it.startsWith("www.", ignoreCase = true) }
            ?.let { "https://$it" }
        else -> null
    }

// JetBrains Markdown prepares the destination for an HTML attribute.
private fun String.fromHtmlLink(): String =
    replace("&quot;", "%22").replace("&lt;", "%3C").replace("&gt;", "%3E").replace("&amp;", "&")

private val releaseNotesComponents = markdownComponents(
    alert = { alert ->
        val type = alert.node.findAlertType(alert.content) ?: MarkdownAlertType.NOTE
        val title = when (type) {
            MarkdownAlertType.NOTE -> "说明"
            MarkdownAlertType.TIP -> "提示"
            MarkdownAlertType.IMPORTANT -> "重要"
            MarkdownAlertType.WARNING -> "警告"
            MarkdownAlertType.CAUTION -> "注意"
        }
        MarkdownAlert(alert.content, alert.node, type, title = title)
    },
    custom = { type, model ->
        if (type == MarkdownElementTypes.HTML_BLOCK) {
            Text(model.node.getTextInNode(model.content).toString())
        }
    },
)

@Composable
internal fun ReleaseNotes(state: State, plainText: String, openLink: (String) -> Unit) {
    val material = LocalAppUiStyle.current == AppUiStyle.MATERIAL
    val style = if (material) MaterialTheme.typography.bodyMedium else MiuixTheme.textStyles.body2
    val textColor = if (material) MaterialTheme.colorScheme.onSurface else MiuixTheme.colorScheme.onSurface
    val linkColor = if (material) MaterialTheme.colorScheme.primary else MiuixTheme.colorScheme.primary
    val outline = if (material) MaterialTheme.colorScheme.outlineVariant else textColor.copy(alpha = .15f)
    val heading = style.copy(fontWeight = FontWeight.SemiBold)
    val currentOpenLink = rememberUpdatedState(openLink)
    val safeUriHandler = remember {
        object : UriHandler {
            override fun openUri(uri: String) = currentOpenLink.value(uri)
        }
    }
    CompositionLocalProvider(LocalUriHandler provides safeUriHandler) {
        Markdown(
            state = state,
            modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp),
            colors = markdownColor(
                text = textColor,
                codeBackground = textColor.copy(alpha = .08f),
                dividerColor = outline,
                tableBackground = textColor.copy(alpha = .04f),
                darkTheme = LocalAppDark.current,
            ),
            typography = markdownTypography(
                h1 = heading.copy(fontSize = style.fontSize * 1.25f),
                h2 = heading.copy(fontSize = style.fontSize * 1.12f),
                h3 = heading, h4 = heading, h5 = heading, h6 = heading,
                text = style, quote = style, paragraph = style, ordered = style, bullet = style,
                list = style, table = style,
                code = style.copy(fontFamily = FontFamily.Monospace),
                textLink = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
                alertTitle = heading,
            ),
            components = releaseNotesComponents,
            success = { parsed, components, modifier ->
                val settings = annotatorSettings()
                val linkAnnotator = markdownAnnotator { content, node ->
                    val destination = releaseNoteLinkTarget(node, content, parsed.referenceLinkHandler)
                        ?: return@markdownAnnotator false
                    val label = when (node.type) {
                        GFMTokenTypes.GFM_AUTOLINK -> node
                        MarkdownElementTypes.SHORT_REFERENCE_LINK ->
                            node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_LABEL }
                        else -> node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_TEXT }
                    } ?: return@markdownAnnotator false
                    withLink(LinkAnnotation.Url(destination, settings.linkTextSpanStyle) {
                        safeUriHandler.openUri(destination)
                    }) {
                        if (label === node) {
                            append(label.getUnescapedTextInNode(content))
                        } else {
                            buildMarkdownAnnotatedString(
                                content, label.children.drop(1).dropLast(1).mapAutoLinkToType(), settings,
                            )
                        }
                    }
                    true
                }
                CompositionLocalProvider(LocalMarkdownAnnotator provides linkAnnotator) {
                    LazyColumn(modifier) {
                        items(parsed.node.children) { node ->
                            MarkdownElement(node = node, components = components, content = parsed.content)
                        }
                    }
                }
            },
            error = { Text(plainText, it.verticalScroll(rememberScrollState())) },
        )
    }
}
