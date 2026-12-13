package es.rogertp.onda.ui.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import es.rogertp.onda.R
import es.rogertp.onda.core.chat.ChatItem
import es.rogertp.onda.core.chat.ChatLayout
import es.rogertp.onda.core.model.ChatLine
import es.rogertp.onda.core.model.ChatStyle
import es.rogertp.onda.core.model.LineKind
import es.rogertp.onda.ui.components.NickAvatar
import es.rogertp.onda.ui.text.IrcText
import es.rogertp.onda.ui.theme.Onda
import es.rogertp.onda.ui.util.dayLabel
import es.rogertp.onda.ui.util.rankName

/** Lo que la lista necesita saber para pintar y avisar de los toques. */
@Immutable
class MessageListConfig(
    val style: ChatStyle,
    val isChannel: Boolean,
    val textScale: Float,
    val onNick: (String) -> Unit,
    val onMessageLongPress: (ChatLine) -> Unit,
    val onChannel: (String) -> Unit,
)

/**
 * La conversación. Va «al revés» (lo nuevo abajo y anclado al final), así que `items` se recorre desde el último.
 */
@Composable
fun MessageList(
    items: List<ChatItem>,
    listState: LazyListState,
    config: MessageListConfig,
    expanded: SnapshotStateMap<Long, Boolean>,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(vertical = 8.dp),
) {
    LazyColumn(
        modifier = modifier,
        state = listState,
        reverseLayout = true,
        contentPadding = contentPadding,
    ) {
        items(
            count = items.size,
            key = { items[items.size - 1 - it].key },
            contentType = {
                when (items[items.size - 1 - it]) {
                    is ChatItem.Message -> 0
                    is ChatItem.System -> 1
                    is ChatItem.Events -> 2
                    is ChatItem.Day -> 3
                    ChatItem.Unread -> 4
                }
            },
        ) { index ->
            when (val item = items[items.size - 1 - index]) {
                is ChatItem.Message -> if (config.style == ChatStyle.BUBBLES) BubbleRow(item, config) else CompactRow(item.line, config)
                is ChatItem.System -> SystemRow(item.line, config)
                is ChatItem.Events -> EventsRow(item, expanded, config)
                is ChatItem.Day -> DayRow(item)
                ChatItem.Unread -> UnreadRow()
            }
        }
    }
}

private fun bubbleShape(self: Boolean, first: Boolean, last: Boolean): Shape {
    val big = 18.dp
    val small = 5.dp
    return if (self) {
        RoundedCornerShape(topStart = big, bottomStart = big, topEnd = if (first) big else small, bottomEnd = if (last) big else small)
    } else {
        RoundedCornerShape(topEnd = big, bottomEnd = big, topStart = if (first) big else small, bottomStart = if (last) big else small)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BubbleRow(item: ChatItem.Message, config: MessageListConfig) {
    val line = item.line
    val self = line.self
    val colors = Onda.colors
    val haptics = LocalHapticFeedback.current
    val showAvatar = !self && config.isChannel
    val mention = line.highlight && config.isChannel
    val container = when {
        self -> colors.bubbleSelf
        mention -> colors.mentionContainer
        else -> colors.bubbleOther
    }
    val content = when {
        self -> colors.onBubbleSelf
        mention -> colors.onMentionContainer
        else -> colors.onBubbleOther
    }
    val shape = bubbleShape(self, item.first, item.last)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = if (self) 56.dp else 8.dp,
                end = if (self) 8.dp else if (showAvatar) 28.dp else 56.dp,
                top = if (item.first) 8.dp else 2.dp,
            ),
        horizontalArrangement = if (self) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom,
    ) {
        if (showAvatar) {
            if (item.last) {
                NickAvatar(line.nick, 32.dp, Modifier.clip(CircleShape).clickable(onClickLabel = stringResource(R.string.ver_persona, line.nick)) { config.onNick(line.nick) })
            } else {
                Spacer(Modifier.width(32.dp))
            }
            Spacer(Modifier.width(8.dp))
        }
        Column(
            modifier = Modifier
                .clip(shape)
                .background(container)
                .then(if (mention) Modifier.border(1.dp, colors.mention.copy(alpha = 0.55f), shape) else Modifier)
                .combinedClickable(
                    onLongClickLabel = stringResource(R.string.opciones_mensaje),
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        config.onMessageLongPress(line)
                    },
                    onClick = {},
                )
                .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 7.dp),
        ) {
            if (showAvatar && item.first) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        line.nick,
                        color = colors.nick(line.nick),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier.clickable { config.onNick(line.nick) },
                    )
                    val rank = rankName(line.prefix)
                    if (rank != null) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            rank,
                            style = MaterialTheme.typography.labelSmall,
                            color = content.copy(alpha = 0.7f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(content.copy(alpha = 0.08f))
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                }
            }
            BubbleText(line, content, config)
        }
    }
}

private val TimeSlot = mapOf(
    "t" to InlineTextContent(Placeholder(width = 40.sp, height = 14.sp, placeholderVerticalAlign = PlaceholderVerticalAlign.TextBottom)) { },
)

/** El texto del mensaje con la hora al final de la última línea, como en las apps de mensajería. */
@Composable
private fun BubbleText(line: ChatLine, content: Color, config: MessageListConfig) {
    val colors = Onda.colors
    val link = if (line.self) content else colors.link
    val text = remember(line.id, line.text, colors.dark, link) {
        val body = when (line.kind) {
            LineKind.ACTION -> buildAnnotatedString {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    append(line.nick)
                    append(' ')
                    append(IrcText.build(line.text, colors.dark, link, config.onChannel))
                }
            }
            else -> IrcText.build(line.text, colors.dark, link, config.onChannel)
        }
        buildAnnotatedString {
            append(body)
            appendInlineContent("t", " ")
        }
    }
    val base = MaterialTheme.typography.bodyLarge
    Box {
        Text(
            text,
            color = content,
            style = base.copy(fontSize = base.fontSize * config.textScale, lineHeight = base.lineHeight * config.textScale),
            inlineContent = TimeSlot,
        )
        Text(
            ChatLayout.clock(line.time),
            style = MaterialTheme.typography.labelSmall,
            color = content.copy(alpha = 0.62f),
            modifier = Modifier.align(Alignment.BottomEnd),
        )
    }
}

/** Estilo «IRC clásico»: hora, apodo y texto seguidos, sin burbujas. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CompactRow(line: ChatLine, config: MessageListConfig) {
    val colors = Onda.colors
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val text = remember(line.id, line.text, colors.dark) {
        val nickColor = if (line.self) scheme.primary else colors.nick(line.nick)
        val head = buildAnnotatedString {
            withStyle(SpanStyle(color = scheme.onSurfaceVariant, fontSize = 12.sp)) { append(ChatLayout.clock(line.time)) }
            append("  ")
            val nickStyle = TextLinkStyles(SpanStyle(color = nickColor, fontWeight = FontWeight.SemiBold))
            val start = length
            if (line.kind == LineKind.ACTION) append("• ")
            append(line.prefix.take(1))
            append(line.nick)
            addLink(LinkAnnotation.Clickable("nick", nickStyle) { config.onNick(line.nick) }, start, length)
            append(if (line.kind == LineKind.ACTION) " " else "  ")
        }
        IrcText.build(line.text, colors.dark, colors.link, config.onChannel, prefix = head)
    }
    val base = MaterialTheme.typography.bodyMedium
    Text(
        text,
        style = base.copy(
            fontSize = base.fontSize * config.textScale,
            lineHeight = base.lineHeight * config.textScale,
            fontStyle = if (line.kind == LineKind.ACTION) FontStyle.Italic else FontStyle.Normal,
        ),
        color = scheme.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (line.highlight && config.isChannel) Modifier.background(colors.mentionContainer.copy(alpha = 0.6f)) else Modifier)
            .combinedClickable(
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    config.onMessageLongPress(line)
                },
                onClick = {},
            )
            .padding(horizontal = 12.dp, vertical = 2.dp),
    )
}

@Composable
private fun systemStyle(): TextStyle = MaterialTheme.typography.labelMedium.copy(lineHeight = 17.sp, textAlign = TextAlign.Center)

@Composable
private fun SystemRow(line: ChatLine, config: MessageListConfig) {
    val scheme = MaterialTheme.colorScheme
    val colors = Onda.colors
    val color = when {
        line.kind == LineKind.ERROR -> scheme.error
        line.highlight -> colors.mention
        else -> scheme.onSurfaceVariant
    }
    val text = remember(line.id, line.text, colors.dark) {
        if (line.kind == LineKind.TOPIC || line.kind == LineKind.SERVER || line.kind == LineKind.INFO) {
            IrcText.build(line.text, colors.dark, colors.link, config.onChannel)
        } else {
            AnnotatedString(es.rogertp.onda.core.irc.Formatting.strip(line.text))
        }
    }
    Text(
        text,
        style = systemStyle(),
        color = color,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 36.dp, vertical = 5.dp),
    )
}

@Composable
private fun EventsRow(item: ChatItem.Events, expanded: SnapshotStateMap<Long, Boolean>, config: MessageListConfig) {
    val scheme = MaterialTheme.colorScheme
    val open = expanded[item.key] == true
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = stringResource(if (open) R.string.ocultar_detalle else R.string.ver_detalle)) {
                if (open) expanded.remove(item.key) else expanded[item.key] = true
            }
            .animateContentSize()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(item.summary, style = systemStyle(), color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f, fill = false))
            Icon(
                if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.padding(start = 2.dp).size(16.dp),
            )
        }
        if (open) {
            for (l in item.lines) {
                Text(
                    "${ChatLayout.clock(l.time)}  ${l.text}${if (l.detail.isNotEmpty()) "  ·  ${l.detail}" else ""}",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.85f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun DayRow(item: ChatItem.Day) {
    Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
        Text(
            dayLabel(item.time),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .semantics { heading() },
        )
    }
}

@Composable
private fun UnreadRow() {
    val color = MaterialTheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(Modifier.weight(1f), color = color.copy(alpha = 0.4f))
        Text(
            stringResource(R.string.mensajes_nuevos),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = color,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        HorizontalDivider(Modifier.weight(1f), color = color.copy(alpha = 0.4f))
    }
}
