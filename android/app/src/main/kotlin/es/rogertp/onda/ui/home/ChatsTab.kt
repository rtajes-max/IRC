package es.rogertp.onda.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RemoveModerator
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import es.rogertp.onda.R
import es.rogertp.onda.core.irc.Formatting
import es.rogertp.onda.core.model.BufferId
import es.rogertp.onda.core.model.BufferKind
import es.rogertp.onda.core.model.ChatSummary
import es.rogertp.onda.core.model.ConnState
import es.rogertp.onda.core.model.LineKind
import es.rogertp.onda.core.model.NetworkStatus
import es.rogertp.onda.ui.components.ChatAvatar
import es.rogertp.onda.ui.components.EmptyState
import es.rogertp.onda.ui.components.OndaLogo
import es.rogertp.onda.ui.components.SettingRow
import es.rogertp.onda.ui.components.StatusDot
import es.rogertp.onda.ui.theme.Onda
import es.rogertp.onda.ui.theme.onMention
import es.rogertp.onda.ui.util.listTime

/**
 * Pestañas «Canales» y «Privados» (según [kind]): tus chats de ese tipo, con lo último que se ha dicho en cada
 * uno. Los canales están siempre en el mismo sitio; los privados, con el más reciente arriba.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatsTab(
    state: HomeState,
    actions: HomeActions,
    kind: BufferKind,
    onExplore: () -> Unit,
    modifier: Modifier = Modifier,
    selected: BufferId? = null,
    initialNewChat: Boolean = false,
    /** El logotipo junto al título (sobra cuando ya está en la barra lateral de las tabletas). */
    logo: Boolean = true,
) {
    val privates = kind == BufferKind.QUERY
    val chats = if (privates) state.privates else state.channels
    var newChat by rememberSaveable { mutableStateOf(initialNewChat) }
    var options by remember { mutableStateOf<ChatSummary?>(null) }
    var networkSheet by rememberSaveable { mutableStateOf<String?>(null) }
    val multi = state.shown.size > 1

    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (logo) {
                        OndaLogo(30.dp)
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(stringResource(if (privates) R.string.tab_privados else R.string.tab_canales), fontWeight = FontWeight.SemiBold)
                }
            },
        )
        for (n in state.shown) {
            if (n.state != ConnState.CONNECTED) NetworkBanner(n, onClick = { networkSheet = n.id }, onConnect = { actions.connect(n.id) })
        }
        Box(Modifier.weight(1f)) {
            if (chats.isEmpty() && privates) {
                EmptyState(
                    title = stringResource(R.string.sin_privados),
                    text = stringResource(R.string.sin_privados_explicacion),
                    modifier = Modifier.align(Alignment.Center).testTag("privados-vacio"),
                    art = { EmptyArt(Icons.AutoMirrored.Rounded.Chat) },
                ) {
                    Button(onClick = { newChat = true }) {
                        Icon(Icons.Rounded.Edit, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.escribir_a_alguien))
                    }
                }
            } else if (chats.isEmpty()) {
                EmptyState(
                    title = stringResource(R.string.sin_mis_canales),
                    text = stringResource(R.string.sin_mis_canales_explicacion),
                    modifier = Modifier.align(Alignment.Center).testTag("canales-vacio"),
                    art = { OndaLogo(72.dp) },
                ) {
                    Button(onClick = onExplore) {
                        Icon(Icons.Rounded.Explore, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.explorar_canales))
                    }
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = { newChat = true }) { Text(stringResource(R.string.escribir_canal)) }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize().testTag(if (privates) "privados" else "canales"), contentPadding = PaddingValues(top = 4.dp, bottom = 96.dp)) {
                    items(chats, key = { it.id.toString() }) { chat ->
                        ChatRow(
                            chat = chat,
                            now = state.now,
                            showNetwork = multi,
                            selected = chat.id == selected,
                            onClick = { actions.openChat(chat.id) },
                            onLongClick = { options = chat },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
            }
            // Con la lista vacía el botón ya está en el centro de la pantalla: no hace falta repetirlo abajo.
            if (chats.isNotEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = { newChat = true },
                    icon = { Icon(if (privates) Icons.Rounded.Edit else Icons.Rounded.Add, null) },
                    text = { Text(stringResource(if (privates) R.string.nuevo_privado else R.string.entrar_en_canal)) },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).testTag("nuevo"),
                )
            }
        }
    }

    if (newChat) {
        NewChatSheet(
            channel = !privates,
            networks = state.shown,
            onGo = { network, target -> newChat = false; actions.newChat(network, target) },
            onExplore = { newChat = false; onExplore() },
            onDismiss = { newChat = false },
        )
    }
    options?.let { chat ->
        ChatOptionsSheet(
            chat = chat,
            onMute = { actions.setMuted(chat.id, !chat.muted); options = null },
            onClose = { actions.closeChat(chat.id); options = null },
            onDismiss = { options = null },
        )
    }
    networkSheet?.let { id -> NetworkSheet(id, state, actions, onDismiss = { networkSheet = null }) }
}

/** El dibujo de una lista vacía: un icono grande sobre un círculo suave. */
@Composable
private fun EmptyArt(icon: ImageVector) {
    Box(Modifier.size(88.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(40.dp))
    }
}

/** Aviso bajo la barra: una red que no está conectada, y qué está pasando con ella. */
@Composable
private fun NetworkBanner(n: NetworkStatus, onClick: () -> Unit, onConnect: () -> Unit) {
    val connecting = n.state == ConnState.CONNECTING
    // Desconectada porque así se pidió: no es un fallo, y se queda así hasta que se pulse «Conectar».
    val off = !connecting && !n.wanted
    val colors = MaterialTheme.colorScheme
    val content = if (connecting) colors.onSecondaryContainer else if (off) colors.onSurface else colors.onErrorContainer
    Surface(
        color = if (connecting) colors.secondaryContainer else if (off) colors.surfaceContainerHighest else colors.errorContainer,
        contentColor = content,
        shape = MaterialTheme.shapes.large,
        onClick = onClick,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp).defaultMinSize(minHeight = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            if (connecting) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onSecondaryContainer)
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        connecting -> stringResource(R.string.conectando_a, n.name)
                        off -> stringResource(R.string.desconectado_de, n.name)
                        n.retryAt > 0 -> stringResource(R.string.reintentando, n.name)
                        else -> stringResource(R.string.red_desconectada, n.name)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                if (n.error.isNotEmpty() && !connecting) Text(n.error, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (!connecting) {
                TextButton(onClick = onConnect) {
                    Text(stringResource(if (n.retryAt > 0) R.string.reintentar_ya else R.string.conectar), color = if (off) colors.primary else content, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(
    chat: ChatSummary,
    now: Long,
    showNetwork: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val unread = chat.unread > 0
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(MaterialTheme.shapes.large)
            .then(if (selected) Modifier.background(colors.secondaryContainer) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChatAvatar(chat.kind, chat.title, 52.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        chat.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (unread) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (showNetwork && chat.networkName.isNotEmpty()) {
                        Spacer(Modifier.width(6.dp))
                        Text(chat.networkName, style = MaterialTheme.typography.labelSmall, color = colors.outline, maxLines = 1)
                    }
                    if (chat.muted) {
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Rounded.NotificationsOff, stringResource(R.string.silenciado), tint = colors.outline, modifier = Modifier.size(15.dp))
                    }
                }
                if (chat.lastTime > 0) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        listTime(chat.lastTime, now),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (unread && !chat.muted) colors.primary else colors.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    preview(chat),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (!chat.joined) colors.error else if (unread) colors.onSurface else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (chat.mentions > 0) {
                    Spacer(Modifier.width(6.dp))
                    CountBadge("@", Onda.colors.mention, Onda.colors.onMention)
                }
                if (unread) {
                    Spacer(Modifier.width(6.dp))
                    CountBadge(
                        if (chat.unread > 99) "99+" else chat.unread.toString(),
                        if (chat.muted) colors.surfaceContainerHighest else colors.primary,
                        if (chat.muted) colors.onSurfaceVariant else colors.onPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun CountBadge(text: String, container: androidx.compose.ui.graphics.Color, content: androidx.compose.ui.graphics.Color) {
    Box(
        Modifier.defaultMinSize(minWidth = 22.dp, minHeight = 22.dp).clip(CircleShape).background(container).padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = content, fontSize = 12.sp)
    }
}

@Composable
private fun preview(chat: ChatSummary) = buildAnnotatedString {
    if (!chat.joined) {
        append(stringResource(R.string.fuera_del_canal))
        return@buildAnnotatedString
    }
    val text = Formatting.strip(chat.lastText).replace('\n', ' ')
    when {
        chat.lastKind == null -> append(
            stringResource(
                when (chat.kind) {
                    BufferKind.CHANNEL -> R.string.vista_canal_vacio
                    BufferKind.QUERY -> R.string.vista_privado_vacio
                    BufferKind.STATUS -> R.string.mensajes_del_servidor
                },
            ),
        )
        chat.lastKind == LineKind.ACTION -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(chat.lastNick + " " + text) }
        chat.lastKind!!.isMessage -> {
            if (chat.lastSelf) withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(stringResource(R.string.tu) + ": ") }
            else if (chat.kind == BufferKind.CHANNEL && chat.lastNick.isNotEmpty()) withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(chat.lastNick + ": ") }
            append(text)
        }
        else -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(text) }
    }
}

/**
 * Entrar en un canal ([channel]) o abrir un privado escribiendo el nombre. En la de canales no hace falta
 * poner la almohadilla; en la de privados, si se escribe un canal, se entra en él igualmente.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewChatSheet(channel: Boolean, networks: List<NetworkStatus>, onGo: (network: String, target: String) -> Unit, onExplore: () -> Unit, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var target by rememberSaveable { mutableStateOf("") }
    var network by rememberSaveable { mutableStateOf(networks.firstOrNull { it.state == ConnState.CONNECTED }?.id ?: networks.firstOrNull()?.id ?: "") }
    val focus = remember { FocusRequester() }
    val typed = target.trim()
    val named = typed.startsWith("#") || typed.startsWith("&")
    val clean = if (channel && typed.isNotEmpty() && !named) "#$typed" else typed
    val isChannel = channel || named
    val ok = if (isChannel) clean.length >= 2 else clean.isNotEmpty()
    fun go() {
        if (ok && network.isNotEmpty()) onGo(network, clean)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.padding(horizontal = 24.dp).navigationBarsPadding()) {
            Text(stringResource(if (channel) R.string.entrar_en_canal else R.string.nuevo_privado), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(if (channel) R.string.entrar_en_canal_explicacion else R.string.nuevo_privado_explicacion),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (networks.size > 1) {
                Spacer(Modifier.height(12.dp))
                Row {
                    for (n in networks) {
                        FilterChip(selected = n.id == network, onClick = { network = n.id }, label = { Text(n.name) })
                        Spacer(Modifier.width(8.dp))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = target,
                onValueChange = { target = it.replace(" ", "").take(60) },
                placeholder = { Text(stringResource(if (channel) R.string.nombre_del_canal else R.string.apodo_de_la_persona)) },
                singleLine = true,
                shape = MaterialTheme.shapes.large,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { go() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("destino"),
            )
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (channel) {
                    OutlinedButton(onClick = onExplore, modifier = Modifier.weight(1f).height(48.dp)) {
                        Icon(Icons.Rounded.Explore, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.tab_explorar))
                    }
                    Spacer(Modifier.width(12.dp))
                }
                Button(onClick = ::go, enabled = ok, modifier = Modifier.weight(1f).height(48.dp).testTag("ir")) {
                    Text(stringResource(if (isChannel) R.string.entrar else R.string.abrir_privado))
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

@Composable
private fun SheetRow(icon: ImageVector, text: String, onClick: () -> Unit, danger: Boolean = false, subtitle: String? = null) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    SettingRow(
        title = text,
        subtitle = subtitle,
        onClick = onClick,
        leading = { Icon(icon, null, tint = if (danger) color else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp)) },
        modifier = Modifier.padding(horizontal = 8.dp),
    )
}

/** Lo que sale al mantener pulsado un chat de la lista. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatOptionsSheet(chat: ChatSummary, onMute: () -> Unit, onClose: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                ChatAvatar(chat.kind, chat.title, 40.dp)
                Spacer(Modifier.width(12.dp))
                Text(chat.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            SheetRow(
                if (chat.muted) Icons.Rounded.NotificationsActive else Icons.Rounded.NotificationsOff,
                stringResource(if (chat.muted) R.string.quitar_silencio else R.string.silenciar),
                onMute,
            )
            if (chat.kind == BufferKind.CHANNEL) SheetRow(Icons.AutoMirrored.Rounded.ExitToApp, stringResource(R.string.salir_del_canal), onClose, danger = true)
            else SheetRow(Icons.Rounded.Close, stringResource(R.string.cerrar_chat), onClose, danger = true)
        }
    }
}

/** La ficha de la red [id], con sus botones ya enchufados a las acciones de inicio. */
@Composable
fun NetworkSheet(id: String, state: HomeState, actions: HomeActions, onDismiss: () -> Unit) {
    val status = state.networks.firstOrNull { it.id == id }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    if (status == null) {
        LaunchedEffect(id) { onDismiss() }
        return
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.eliminar_red_pregunta, status.name)) },
            text = { Text(stringResource(R.string.eliminar_red_explicacion)) },
            confirmButton = {
                TextButton(onClick = { confirmRemove = false; onDismiss(); actions.removeNetwork(id) }) {
                    Text(stringResource(R.string.eliminar), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.cancelar)) } },
        )
    } else {
        // Con otra red en marcha, lo normal es cambiarse a esta (como en mIRC); estar en las dos a la vez también se puede.
        val running = state.networks.filter { it.id != id && it.wanted }
        NetworkSheet(
            status = status,
            onConnect = { actions.connect(id) },
            onSwitch = if (running.isEmpty()) null else ({ onDismiss(); actions.switchNetwork(id) }),
            alsoLabel = if (running.size == 1) stringResource(R.string.conectar_tambien, running[0].name) else stringResource(R.string.conectar_tambien_varias),
            onDisconnect = { actions.disconnect(id) },
            // Lo de operador y el certificado solo sale en las redes que lo tienen puesto, y con conexión.
            onOper = if (status.state == ConnState.CONNECTED && status.canOper && !status.oper) ({ onDismiss(); actions.requestOper(id) }) else null,
            onDropOper = if (status.state == ConnState.CONNECTED && status.oper) ({ onDismiss(); actions.dropOper(id) }) else null,
            onEnrollCert = if (status.state == ConnState.CONNECTED && status.certUnknown) ({ onDismiss(); actions.enrollCert(id) }) else null,
            onConsole = { onDismiss(); actions.openConsole(id) },
            onEdit = { onDismiss(); actions.editNetwork(id) },
            onRemove = { confirmRemove = true },
            onDismiss = onDismiss,
        )
    }
}

/** Ficha de una red: cómo está y qué se puede hacer con ella. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkSheet(
    status: NetworkStatus,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    /** Cambiarse a esta red dejando las demás; nulo si no hay ninguna otra en marcha (entonces basta «Conectar»). */
    onSwitch: (() -> Unit)? = null,
    alsoLabel: String = "",
    /** Pedir el estado de operador de red con los datos guardados; nulo si la red no los tiene o ya se es operador. */
    onOper: (() -> Unit)? = null,
    /** Dejar el estado de operador de red; nulo si no se tiene. */
    onDropOper: (() -> Unit)? = null,
    /** Dar de alta el certificado en la cuenta; nulo si la red ya lo conoce (o no hay certificado). */
    onEnrollCert: (() -> Unit)? = null,
    onConsole: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    // Entera desde el principio: a media altura, en pantallas no muy altas, la última fila quedaba cortada.
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusDot(status.state)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(status.name, style = MaterialTheme.typography.titleLarge)
                    Text(networkStateText(status), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (status.error.isNotEmpty() && status.state != ConnState.CONNECTED) {
                        Text(status.error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    } else if (status.state == ConnState.DISCONNECTED && !status.wanted) {
                        Text(stringResource(R.string.desconectada_explicacion), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            when (status.state) {
                ConnState.CONNECTED -> SheetRow(Icons.Rounded.PowerSettingsNew, stringResource(R.string.desconectar), onDisconnect)
                ConnState.CONNECTING -> SheetRow(Icons.Rounded.PowerSettingsNew, stringResource(R.string.dejar_de_intentar), onDisconnect)
                ConnState.DISCONNECTED -> if (onSwitch != null) {
                    SheetRow(Icons.Rounded.SwapHoriz, stringResource(R.string.cambiar_a_esta_red), onSwitch)
                    SheetRow(Icons.Rounded.Add, alsoLabel, onConnect)
                } else {
                    SheetRow(Icons.Rounded.Refresh, stringResource(R.string.conectar), onConnect)
                }
            }
            if (onEnrollCert != null) {
                SheetRow(Icons.Rounded.VerifiedUser, stringResource(R.string.cert_dar_de_alta), onEnrollCert, subtitle = stringResource(R.string.cert_dar_de_alta_explicacion))
            }
            if (onOper != null) SheetRow(Icons.Rounded.Shield, stringResource(R.string.oper_pedir), onOper)
            if (onDropOper != null) SheetRow(Icons.Rounded.RemoveModerator, stringResource(R.string.oper_dejar), onDropOper)
            SheetRow(Icons.Rounded.Dns, stringResource(R.string.mensajes_del_servidor), onConsole)
            SheetRow(Icons.Rounded.Edit, stringResource(R.string.editar_red), onEdit)
            SheetRow(Icons.Rounded.DeleteOutline, stringResource(R.string.eliminar_red), onRemove, danger = true)
        }
    }
}

@Composable
fun networkStateText(n: NetworkStatus): String = when (n.state) {
    ConnState.CONNECTED -> {
        val connected = if (n.nick.isNotEmpty()) stringResource(R.string.conectado_como, n.nick) else stringResource(R.string.conectado)
        if (n.oper) stringResource(R.string.estado_operador, connected) else connected
    }
    ConnState.CONNECTING -> stringResource(R.string.conectando)
    ConnState.DISCONNECTED -> stringResource(if (n.retryAt > 0) R.string.sin_conexion_reintentando else if (!n.wanted) R.string.desconectada else R.string.sin_conexion)
}
