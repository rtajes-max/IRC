package es.rogertp.onda.ui.sheets

import android.content.ClipData
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import es.rogertp.onda.R
import es.rogertp.onda.core.chat.ChatLayout
import es.rogertp.onda.core.irc.Formatting
import es.rogertp.onda.core.irc.Irc
import es.rogertp.onda.core.model.BufferKind
import es.rogertp.onda.core.model.BufferState
import es.rogertp.onda.core.model.ChannelUser
import es.rogertp.onda.core.model.ChatLine
import es.rogertp.onda.core.model.LineKind
import es.rogertp.onda.core.model.WhoisInfo
import es.rogertp.onda.core.text.Numerics
import es.rogertp.onda.ui.chat.ChatActions
import es.rogertp.onda.ui.components.ChatAvatar
import es.rogertp.onda.ui.components.NickAvatar
import es.rogertp.onda.ui.text.IrcText
import es.rogertp.onda.ui.theme.Onda
import es.rogertp.onda.ui.util.rankName
import kotlinx.coroutines.launch

private val SheetItemColors
    @Composable get() = ListItemDefaults.colors(containerColor = Color.Transparent)

@Composable
private fun SheetAction(
    icon: ImageVector,
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    hint: String? = null,
    danger: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val tint = when {
        !enabled -> scheme.onSurface.copy(alpha = 0.38f)
        danger -> scheme.error
        else -> scheme.onSurface
    }
    ListItem(
        headlineContent = { Text(text, color = tint) },
        leadingContent = { Icon(icon, contentDescription = null, tint = if (enabled && !danger) scheme.onSurfaceVariant else tint) },
        trailingContent = hint?.let { { Text(it, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, color = scheme.onSurfaceVariant.copy(alpha = if (enabled) 0.7f else 0.38f)) } },
        colors = SheetItemColors,
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
    )
}

@Composable
private fun RowScope.BigAction(icon: ImageVector, text: String, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        modifier = Modifier.weight(1f).height(64.dp),
        shape = RoundedCornerShape(18.dp),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
            Spacer(Modifier.height(4.dp))
            Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Pregunta antes de una acción de moderación, con un motivo opcional. */
@Composable
private fun ConfirmDialog(title: String, text: String, confirm: String, withReason: Boolean, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var reason by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(text)
                if (withReason) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = reason,
                        onValueChange = { reason = it.take(200) },
                        label = { Text(stringResource(R.string.motivo_opcional)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(reason.trim()) }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancelar)) } },
    )
}

private enum class Moderation { KICK, BAN, KICKBAN }

/** Ficha de una persona: quién es y qué puedes hacer con ella. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserSheet(
    nick: String,
    state: BufferState,
    whois: WhoisInfo?,
    ignored: Boolean,
    actions: ChatActions,
    onMention: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun close(then: () -> Unit = {}) {
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            onDismiss()
            then()
        }
    }
    LaunchedEffect(nick) { actions.requestWhois(nick) }
    val user = state.users.firstOrNull { Irc.lower(it.nick) == Irc.lower(nick) }
    val isMe = Irc.lower(nick) == Irc.lower(state.myNick)
    val isChannel = state.kind == BufferKind.CHANNEL
    var confirm by remember { mutableStateOf<Moderation?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().testTag("ficha")) {
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                NickAvatar(nick, 56.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(nick, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        val rank = if (isMe) stringResource(R.string.tu) else rankName(user?.prefix ?: "")
                        if (rank != null) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                rank,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.secondaryContainer).padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    val sub = when {
                        whois == null || whois.loading -> stringResource(R.string.buscando_informacion)
                        !whois.found -> stringResource(R.string.ya_no_conectado)
                        whois.realname.isNotBlank() -> Formatting.strip(whois.realname)
                        else -> "${whois.user}@${whois.host}"
                    }
                    Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (whois != null && !whois.loading && whois.found) WhoisDetails(whois)
            Spacer(Modifier.height(16.dp))
            if (!isMe) {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BigAction(Icons.AutoMirrored.Rounded.Chat, stringResource(R.string.privado)) { close { actions.openQuery(nick) } }
                    if (isChannel) BigAction(Icons.Rounded.AlternateEmail, stringResource(R.string.mencionar)) { close(onMention) }
                    BigAction(
                        if (ignored) Icons.Rounded.Person else Icons.Rounded.VisibilityOff,
                        stringResource(if (ignored) R.string.dejar_de_ignorar else R.string.ignorar),
                    ) { close { actions.setIgnored(nick, !ignored) } }
                }
                Spacer(Modifier.height(8.dp))
            }
            if (isChannel && !isMe && user != null) {
                val canMod = state.isHalfOp
                val canOp = state.isOp
                val hasOp = user.prefix.contains('@')
                val hasVoice = user.prefix.contains('+')
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text(
                    stringResource(if (canMod) R.string.moderacion else R.string.moderacion_solo_ops),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                SheetAction(Icons.Rounded.Shield, stringResource(if (hasOp) R.string.quitar_op else R.string.dar_op), { close { actions.setOp(nick, !hasOp) } }, enabled = canOp, hint = if (hasOp) "-o" else "+o")
                SheetAction(Icons.Rounded.RecordVoiceOver, stringResource(if (hasVoice) R.string.quitar_voz else R.string.dar_voz), { close { actions.setVoice(nick, !hasVoice) } }, enabled = canMod, hint = if (hasVoice) "-v" else "+v")
                SheetAction(Icons.Rounded.PersonRemove, stringResource(R.string.expulsar), { confirm = Moderation.KICK }, enabled = canMod, hint = "kick")
                SheetAction(Icons.Rounded.Block, stringResource(R.string.vetar), { confirm = Moderation.BAN }, enabled = canMod, hint = "ban")
                SheetAction(Icons.Rounded.Gavel, stringResource(R.string.vetar_y_expulsar), { confirm = Moderation.KICKBAN }, enabled = canMod, hint = "ban + kick", danger = canMod)
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    when (confirm) {
        Moderation.KICK -> ConfirmDialog(
            stringResource(R.string.expulsar_a, nick), stringResource(R.string.expulsar_explicacion, state.title), stringResource(R.string.expulsar), true,
            onConfirm = { reason -> confirm = null; close { actions.kick(nick, reason) } }, onDismiss = { confirm = null },
        )
        Moderation.BAN -> ConfirmDialog(
            stringResource(R.string.vetar_a, nick), stringResource(R.string.vetar_explicacion, state.title), stringResource(R.string.vetar), false,
            onConfirm = { confirm = null; close { actions.ban(nick, false) } }, onDismiss = { confirm = null },
        )
        Moderation.KICKBAN -> ConfirmDialog(
            stringResource(R.string.vetar_y_expulsar_a, nick), stringResource(R.string.vetar_explicacion, state.title), stringResource(R.string.vetar_y_expulsar), false,
            onConfirm = { confirm = null; close { actions.ban(nick, true) } }, onDismiss = { confirm = null },
        )
        null -> Unit
    }
}

@Composable
private fun WhoisDetails(w: WhoisInfo) {
    val rows = ArrayList<Pair<String, String>>()
    if (w.realname.isNotBlank() && w.host.isNotBlank()) rows.add(stringResource(R.string.dato_direccion) to "${w.user}@${w.host}")
    if (w.account.isNotBlank()) rows.add(stringResource(R.string.dato_cuenta) to w.account)
    w.away?.let { rows.add(stringResource(R.string.dato_ausente) to Formatting.strip(it).ifBlank { stringResource(R.string.si) }) }
    if (w.idleSeconds >= 60) rows.add(stringResource(R.string.dato_inactivo) to Numerics.duration(w.idleSeconds))
    if (w.channels.isNotEmpty()) rows.add(stringResource(R.string.dato_canales) to w.channels.joinToString("  "))
    if (w.oper) rows.add(stringResource(R.string.dato_red) to stringResource(R.string.operador_de_red))
    if (w.secure) rows.add(stringResource(R.string.dato_conexion) to stringResource(R.string.conexion_cifrada))
    if (rows.isEmpty()) return
    Column(
        Modifier
            .padding(start = 16.dp, end = 16.dp, top = 14.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for ((k, v) in rows) {
            Row {
                Text(k, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(84.dp))
                Text(v, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** Opciones de un mensaje (pulsación larga). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageSheet(line: ChatLine, isChannel: Boolean, onReply: () -> Unit, onUser: () -> Unit, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val plain = remember(line.id) { Formatting.strip(line.text) }
    fun close(then: () -> Unit = {}) {
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            onDismiss()
            then()
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.navigationBarsPadding()) {
            Column(
                Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (line.self) stringResource(R.string.tu) else line.nick,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = if (line.self) MaterialTheme.colorScheme.primary else Onda.colors.nick(line.nick),
                        modifier = Modifier.weight(1f),
                    )
                    Text(ChatLayout.clock(line.time), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(plain, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(8.dp))
            if (!line.self && isChannel && line.kind != LineKind.NOTICE) {
                SheetAction(Icons.AutoMirrored.Rounded.Reply, stringResource(R.string.responder), { close(onReply) })
            }
            SheetAction(Icons.Rounded.ContentCopy, stringResource(R.string.copiar_texto), {
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("mensaje", plain))) }
                close()
            })
            if (!line.self && line.nick.isNotEmpty()) {
                SheetAction(Icons.Rounded.Person, stringResource(R.string.ver_persona, line.nick), { onUser() })
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

private fun rankGroup(u: ChannelUser): Int = when (u.prefix.firstOrNull()) {
    '~' -> 0
    '&' -> 1
    '@' -> 2
    '%' -> 3
    '+' -> 4
    else -> 5
}

/** Quién está en el canal, por rangos y con buscador. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun UsersSheet(state: BufferState, onUser: (String) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val groups = remember(state.users, query) {
        val q = query.trim().lowercase()
        state.users.asSequence().filter { q.isEmpty() || it.nick.lowercase().contains(q) }.groupBy(::rankGroup).toSortedMap()
    }
    val titles = listOf(R.string.rango_fundadores, R.string.rango_admins, R.string.rango_ops, R.string.rango_medio_ops, R.string.rango_voz, R.string.rango_resto)
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.testTag("personas")) {
            Text(
                pluralStringResource(R.plurals.personas_en, state.users.size, state.users.size, state.title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.buscar_persona)) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            )
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                for ((rank, users) in groups) {
                    stickyHeader(key = "g$rank") {
                        Text(
                            "${stringResource(titles[rank])} · ${users.size}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 20.dp, vertical = 6.dp),
                        )
                    }
                    items(users, key = { it.nick }) { u ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onUser(u.nick) }.padding(horizontal = 20.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            NickAvatar(u.nick, 36.dp)
                            Spacer(Modifier.width(14.dp))
                            Text(
                                u.nick,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (u.away) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (Irc.lower(u.nick) == Irc.lower(state.myNick)) {
                                Text(stringResource(R.string.tu), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else if (u.away) {
                                Text(stringResource(R.string.ausente), style = MaterialTheme.typography.labelMedium, color = Onda.colors.away)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Información del chat: tema del canal y acciones generales. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelInfoSheet(state: BufferState, actions: ChatActions, onUsers: () -> Unit, onChannel: (String) -> Unit, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val colors = Onda.colors
    val isChannel = state.kind == BufferKind.CHANNEL
    fun close(then: () -> Unit = {}) {
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            onDismiss()
            then()
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                ChatAvatar(state.kind, state.title, 56.dp)
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(if (state.kind == BufferKind.STATUS) state.networkName else state.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(
                        when (state.kind) {
                            BufferKind.CHANNEL -> stringResource(R.string.canal_de, state.networkName)
                            BufferKind.QUERY -> stringResource(R.string.privado_en, state.networkName)
                            BufferKind.STATUS -> stringResource(R.string.mensajes_del_servidor)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (isChannel) {
                Column(
                    Modifier
                        .padding(start = 16.dp, end = 16.dp, top = 14.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(stringResource(R.string.tema), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (state.topic.isBlank()) {
                        Text(stringResource(R.string.sin_tema), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        val topic = remember(state.topic, colors.dark) { IrcText.build(state.topic, colors.dark, colors.link, onChannel) }
                        SelectionContainer { Text(topic, style = MaterialTheme.typography.bodyMedium) }
                    }
                    if (state.modes.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.modos_del_canal, "+" + state.modes.keys.joinToString("")),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (isChannel) {
                SheetAction(Icons.Rounded.Group, pluralStringResource(R.plurals.ver_personas, state.users.size, state.users.size), { onUsers() })
            }
            if (!state.id.isStatus) {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.silenciar_avisos)) },
                    leadingContent = { Icon(Icons.Rounded.NotificationsOff, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    trailingContent = { Switch(checked = state.muted, onCheckedChange = null) },
                    colors = SheetItemColors,
                    modifier = Modifier.toggleable(value = state.muted, role = Role.Switch, onValueChange = { actions.setMuted(it) }),
                )
                SheetAction(
                    Icons.AutoMirrored.Rounded.ExitToApp,
                    stringResource(if (isChannel) R.string.salir_del_canal else R.string.cerrar_chat),
                    { close { actions.leave() } },
                    danger = true,
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
