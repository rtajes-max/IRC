package es.rogertp.onda.ui.chat

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material3.Badge
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import es.rogertp.onda.R
import es.rogertp.onda.core.chat.ChatLayout
import es.rogertp.onda.core.chat.CommandHelp
import es.rogertp.onda.core.chat.Completion
import es.rogertp.onda.core.irc.Formatting
import es.rogertp.onda.core.model.BufferKind
import es.rogertp.onda.core.model.BufferState
import es.rogertp.onda.core.model.ChatLine
import es.rogertp.onda.core.model.Settings
import es.rogertp.onda.core.model.WhoisInfo
import es.rogertp.onda.ui.components.ChatAvatar
import es.rogertp.onda.ui.sheets.ChannelInfoSheet
import es.rogertp.onda.ui.sheets.MessageSheet
import es.rogertp.onda.ui.sheets.UserSheet
import es.rogertp.onda.ui.sheets.UsersSheet
import kotlinx.coroutines.launch

/** Lo que se puede hacer desde una conversación. La pantalla no sabe nada de la red: solo llama aquí. */
interface ChatActions {
    fun send(text: String) {}
    fun saveDraft(text: String) {}
    fun openQuery(nick: String) {}
    fun requestWhois(nick: String) {}
    fun setOp(nick: String, on: Boolean) {}
    fun setVoice(nick: String, on: Boolean) {}
    fun kick(nick: String, reason: String) {}
    fun ban(nick: String, kick: Boolean) {}
    fun setIgnored(nick: String, on: Boolean) {}
    fun joinChannel(name: String) {}
    fun rejoin() {}
    fun leave() {}
    fun setMuted(on: Boolean) {}
    fun reconnect() {}
}

object NoChatActions : ChatActions

/** Qué menú inferior está abierto. */
sealed interface ChatSheet {
    data class User(val nick: String) : ChatSheet
    data class Message(val line: ChatLine) : ChatSheet
    data object Users : ChatSheet
    data object Info : ChatSheet
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    state: BufferState,
    settings: Settings,
    actions: ChatActions,
    modifier: Modifier = Modifier,
    whois: WhoisInfo? = null,
    ignored: Set<String> = emptySet(),
    initialDraft: String = "",
    initialSheet: ChatSheet? = null,
    onBack: (() -> Unit)? = null,
    /** Ficha que conviene abrir ahora (p. ej. la de una persona tras escribir /whois). */
    sheetRequest: ChatSheet? = null,
    onSheetRequestHandled: () -> Unit = {},
) {
    var sheet by remember(state.id) { mutableStateOf(initialSheet) }
    LaunchedEffect(sheetRequest) {
        if (sheetRequest != null) {
            sheet = sheetRequest
            onSheetRequestHandled()
        }
    }
    var field by remember(state.id) { mutableStateOf(TextFieldValue(initialDraft, TextRange(initialDraft.length))) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val expanded = remember(state.id) { mutableStateMapOf<Long, Boolean>() }
    val isChannel = state.kind == BufferKind.CHANNEL

    val items = remember(state.lines, settings.joinParts, state.readMarker) {
        ChatLayout.build(state.lines, settings.joinParts, state.readMarker)
    }
    val config = remember(settings.chatStyle, isChannel, settings.textScale, actions) {
        MessageListConfig(
            style = settings.chatStyle,
            isChannel = isChannel,
            textScale = settings.textScale,
            onNick = { sheet = ChatSheet.User(it) },
            onMessageLongPress = { sheet = ChatSheet.Message(it) },
            onChannel = { actions.joinChannel(it) },
        )
    }

    // Si estás abajo del todo, lo nuevo se ve solo; si has subido a leer, no se te mueve la pantalla.
    val atBottom by remember { derivedStateOf { listState.firstVisibleItemIndex <= 1 } }
    var seenNewest by remember(state.id) { mutableStateOf(state.lines.lastOrNull()?.id ?: 0L) }
    val newest = state.lines.lastOrNull()
    var pending by remember(state.id) { mutableStateOf(0) }
    LaunchedEffect(newest?.id) {
        val n = newest ?: return@LaunchedEffect
        if (n.id == seenNewest) return@LaunchedEffect
        if (atBottom || n.self) {
            listState.scrollToItem(0)
            pending = 0
        } else if (n.kind.isMessage) {
            pending++
        }
        seenNewest = n.id
    }
    LaunchedEffect(atBottom) { if (atBottom) pending = 0 }

    val canWrite = state.connected && (state.joined || !isChannel) && !state.id.isStatus
    val suggestion = remember(field.text, field.selection, state.users) {
        if (!field.selection.collapsed) null
        else Completion.suggest(field.text, field.selection.start, state.users.map { it.nick }, recentTalkers(state))
    }

    fun submit() {
        val text = field.text.trimEnd()
        if (text.isBlank()) return
        actions.send(text)
        field = TextFieldValue("")
        actions.saveDraft("")
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            ChatTopBar(
                state = state,
                onBack = onBack,
                onTitle = { sheet = ChatSheet.Info },
                onUsers = { sheet = ChatSheet.Users },
                actions = actions,
            )
        },
        bottomBar = {
            // El color de la barra llega hasta el borde de la pantalla, por debajo de la barra de gestos.
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
              Column(Modifier.navigationBarsPadding().imePadding()) {
                if (suggestion != null && canWrite) {
                    Suggestions(
                        suggestion,
                        onNick = { nick ->
                            val (t, c) = Completion.applyNick(field.text, suggestion, nick)
                            field = TextFieldValue(t, TextRange(c))
                        },
                        onCommand = { cmd ->
                            val (t, c) = Completion.applyCommand(field.text, suggestion, cmd)
                            field = TextFieldValue(t, TextRange(c))
                        },
                    )
                }
                when {
                    state.id.isStatus -> Composer(field, { field = it }, ::submit, stringResource(R.string.escribe_comando), state.connected, settings.enterSends, mono = true)
                    !state.connected -> NoticeBar(stringResource(R.string.sin_conexion_chat), stringResource(R.string.reconectar)) { actions.reconnect() }
                    isChannel && !state.joined -> NoticeBar(stringResource(R.string.no_estas_en_canal), stringResource(R.string.volver_a_entrar)) { actions.rejoin() }
                    else -> Composer(
                        field,
                        {
                            field = it
                            actions.saveDraft(it.text)
                        },
                        ::submit,
                        stringResource(R.string.mensaje_a, state.title),
                        true,
                        settings.enterSends,
                    )
                }
              }
            }
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (items.isEmpty()) {
                EmptyChat(state)
            } else {
                MessageList(items, listState, config, expanded, Modifier.fillMaxSize().testTag("mensajes"))
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = !atBottom,
                enter = fadeIn() + scaleIn(),
                exit = fadeOut() + scaleOut(),
                modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
            ) {
                Box {
                    SmallFloatingActionButton(
                        onClick = { scope.launch { listState.animateScrollToItem(0) } },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    ) {
                        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = stringResource(R.string.ir_al_final))
                    }
                    if (pending > 0) Badge(Modifier.align(Alignment.TopEnd)) { Text(if (pending > 99) "99+" else pending.toString()) }
                }
            }
        }
    }

    when (val s = sheet) {
        is ChatSheet.User -> UserSheet(
            nick = s.nick,
            state = state,
            whois = whois?.takeIf { it.nick.equals(s.nick, ignoreCase = true) },
            ignored = ignored.contains(s.nick.lowercase()),
            actions = actions,
            onMention = {
                val cur = field.text
                val t = if (cur.isBlank()) "${s.nick}: " else cur.trimEnd() + " ${s.nick} "
                field = TextFieldValue(t, TextRange(t.length))
            },
            onDismiss = { sheet = null },
        )
        is ChatSheet.Message -> MessageSheet(
            line = s.line,
            isChannel = isChannel,
            onReply = {
                val t = "${s.line.nick}: " + field.text
                field = TextFieldValue(t, TextRange(t.length))
            },
            onUser = { sheet = ChatSheet.User(s.line.nick) },
            onDismiss = { sheet = null },
        )
        ChatSheet.Users -> UsersSheet(state = state, onUser = { sheet = ChatSheet.User(it) }, onDismiss = { sheet = null })
        ChatSheet.Info -> ChannelInfoSheet(state = state, actions = actions, onUsers = { sheet = ChatSheet.Users }, onChannel = { actions.joinChannel(it) }, onDismiss = { sheet = null })
        null -> Unit
    }
}

/** Quién ha hablado últimamente (lo más reciente primero), para ordenar las sugerencias de apodos. */
private fun recentTalkers(state: BufferState): List<String> {
    val out = LinkedHashSet<String>()
    val lines = state.lines
    var i = lines.size - 1
    while (i >= 0 && out.size < 12 && lines.size - i < 200) {
        val l = lines[i]
        if (l.kind.isMessage && !l.self && l.nick.isNotEmpty()) out.add(l.nick)
        i--
    }
    return out.toList()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatTopBar(state: BufferState, onBack: (() -> Unit)?, onTitle: () -> Unit, onUsers: () -> Unit, actions: ChatActions) {
    var menu by remember { mutableStateOf(false) }
    val isChannel = state.kind == BufferKind.CHANNEL
    val subtitle = when (state.kind) {
        BufferKind.CHANNEL -> {
            val people = pluralStringResource(R.plurals.personas, state.users.size, state.users.size)
            val topic = Formatting.strip(state.topic)
            when {
                !state.connected -> stringResource(R.string.sin_conexion)
                !state.joined -> stringResource(R.string.fuera_del_canal)
                topic.isBlank() -> people
                else -> "$people · $topic"
            }
        }
        BufferKind.QUERY -> stringResource(R.string.privado_en, state.networkName)
        BufferKind.STATUS -> stringResource(R.string.mensajes_del_servidor)
    }
    TopAppBar(
        title = {
            Row(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClickLabel = stringResource(R.string.ver_informacion), onClick = onTitle)
                    .padding(end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChatAvatar(state.kind, state.title, 38.dp)
                Spacer(Modifier.width(10.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (state.kind == BufferKind.STATUS) state.networkName else state.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (state.muted) {
                            Icon(
                                Icons.Rounded.NotificationsOff,
                                contentDescription = stringResource(R.string.silenciado),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 6.dp).size(16.dp),
                            )
                        }
                    }
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        navigationIcon = {
            if (onBack != null) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.volver)) }
            }
        },
        actions = {
            if (isChannel) {
                IconButton(onClick = onUsers) { Icon(Icons.Rounded.Group, contentDescription = stringResource(R.string.personas_del_canal)) }
            }
            if (!state.id.isStatus) {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.mas_opciones)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(if (state.muted) R.string.quitar_silencio else R.string.silenciar)) },
                        onClick = {
                            menu = false
                            actions.setMuted(!state.muted)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(if (isChannel) R.string.salir_del_canal else R.string.cerrar_chat)) },
                        onClick = {
                            menu = false
                            actions.leave()
                        },
                    )
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    )
}

@Composable
private fun EmptyChat(state: BufferState) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ChatAvatar(state.kind, state.title, 72.dp)
        Spacer(Modifier.size(16.dp))
        Text(
            if (state.kind == BufferKind.STATUS) state.networkName else state.title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.size(6.dp))
        Text(
            stringResource(
                when (state.kind) {
                    BufferKind.CHANNEL -> R.string.canal_vacio
                    BufferKind.QUERY -> R.string.privado_vacio
                    BufferKind.STATUS -> R.string.consola_vacia
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

@Composable
private fun NoticeBar(text: String, action: String, onAction: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            FilledTonalButton(onClick = onAction) { Text(action) }
        }
    }
}

@Composable
private fun Suggestions(s: Completion.Result, onNick: (String) -> Unit, onCommand: (CommandHelp) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        if (s.commands.isNotEmpty()) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 208.dp)) {
                items(s.commands, key = { it.name }) { cmd ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onCommand(cmd) }.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "/${cmd.name}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (cmd.args.isNotEmpty()) {
                            Text(
                                " ${cmd.args}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(
                            cmd.help,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        } else {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(s.nicks, key = { it }) { nick ->
                    SuggestionChip(onClick = { onNick(nick) }, label = { Text(nick) })
                }
            }
        }
    }
}

@Composable
private fun Composer(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    onSend: () -> Unit,
    placeholder: String,
    enabled: Boolean,
    enterSends: Boolean,
    mono: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(color = scheme.surfaceContainer) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            val style = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface, fontFamily = if (mono) FontFamily.Monospace else null)
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                textStyle = style,
                cursorBrush = SolidColor(scheme.primary),
                maxLines = 5,
                keyboardOptions = KeyboardOptions(
                    capitalization = if (mono) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
                    imeAction = if (enterSends) ImeAction.Send else ImeAction.Default,
                ),
                keyboardActions = KeyboardActions(onSend = { onSend() }),
                modifier = Modifier.weight(1f).testTag("escribir"),
                decorationBox = { inner ->
                    Box(
                        Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(scheme.surfaceContainerHighest)
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (value.text.isEmpty()) {
                            Text(placeholder, style = style, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        inner()
                    }
                },
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = onSend,
                enabled = enabled && value.text.isNotBlank(),
                modifier = Modifier.size(48.dp).testTag("enviar"),
            ) {
                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = stringResource(R.string.enviar))
            }
        }
    }
}
