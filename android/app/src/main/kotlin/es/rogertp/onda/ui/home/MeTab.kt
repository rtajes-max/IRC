package es.rogertp.onda.ui.home

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import es.rogertp.onda.R
import es.rogertp.onda.core.model.ChatStyle
import es.rogertp.onda.core.model.ConnState
import es.rogertp.onda.core.model.JoinPartMode
import es.rogertp.onda.core.model.Nicks
import es.rogertp.onda.core.model.ThemeMode
import es.rogertp.onda.ui.components.NickAvatar
import es.rogertp.onda.ui.components.SectionCard
import es.rogertp.onda.ui.components.SectionTitle
import es.rogertp.onda.ui.components.SettingRow
import es.rogertp.onda.ui.components.StatusDot

/** Pestaña «Yo»: tu apodo, tu estado, tus redes y los ajustes, todo a la vista. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeTab(state: HomeState, actions: HomeActions, modifier: Modifier = Modifier) {
    val s = state.settings
    var editNick by rememberSaveable { mutableStateOf(false) }
    var editAway by rememberSaveable { mutableStateOf(false) }
    var joinParts by rememberSaveable { mutableStateOf(false) }
    var networkSheet by rememberSaveable { mutableStateOf<String?>(null) }
    val away = state.networks.any { it.away }
    val online = state.networks.count { it.state == ConnState.CONNECTED }

    Column(modifier.fillMaxSize()) {
        TopAppBar(title = { Text(stringResource(R.string.tab_yo), fontWeight = FontWeight.SemiBold) })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                NickAvatar(state.nick.ifEmpty { "?" }, 72.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(state.nick, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        when {
                            online == 0 -> stringResource(R.string.sin_conexion)
                            away -> stringResource(R.string.estado_ausente)
                            else -> stringResource(R.string.estado_disponible)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FilledTonalIconButton(onClick = { editNick = true }) { Icon(Icons.Rounded.Edit, stringResource(R.string.cambiar_apodo)) }
            }

            Spacer(Modifier.height(8.dp))
            SectionCard {
                SettingRow(
                    title = stringResource(R.string.ausente_titulo),
                    subtitle = if (away) s.awayMessage else stringResource(R.string.ausente_explicacion),
                    onClick = { actions.setAway(!away) },
                    trailing = { Switch(checked = away, onCheckedChange = null) },
                )
                if (away) SettingRow(title = stringResource(R.string.cambiar_mensaje_ausencia), onClick = { editAway = true }, trailing = { Icon(Icons.Rounded.ChevronRight, null) })
            }

            SectionTitle(stringResource(R.string.redes))
            SectionCard {
                for (n in state.networks) {
                    SettingRow(
                        title = n.name,
                        subtitle = if (n.error.isNotEmpty() && n.state == ConnState.DISCONNECTED) n.error else networkStateText(n),
                        subtitleColor = if (n.error.isNotEmpty() && n.state == ConnState.DISCONNECTED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = { networkSheet = n.id },
                        leading = { StatusDot(n.state, Modifier.padding(horizontal = 6.dp)) },
                        trailing = { Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    )
                }
                SettingRow(title = stringResource(R.string.anadir_otra_red), icon = Icons.Rounded.Add, onClick = { actions.addNetwork() })
            }

            SectionTitle(stringResource(R.string.apariencia))
            SectionCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Palette, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(16.dp))
                        Text(stringResource(R.string.tema_app), style = MaterialTheme.typography.bodyLarge)
                    }
                    Spacer(Modifier.height(8.dp))
                    Choice(
                        options = listOf(ThemeMode.SYSTEM to R.string.tema_sistema, ThemeMode.LIGHT to R.string.tema_claro, ThemeMode.DARK to R.string.tema_oscuro),
                        selected = s.theme,
                        onSelect = { v -> actions.updateSettings { it.copy(theme = v) } },
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Forum, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(16.dp))
                        Text(stringResource(R.string.estilo_mensajes), style = MaterialTheme.typography.bodyLarge)
                    }
                    Spacer(Modifier.height(8.dp))
                    Choice(
                        options = listOf(ChatStyle.BUBBLES to R.string.estilo_burbujas, ChatStyle.COMPACT to R.string.estilo_clasico),
                        selected = s.chatStyle,
                        onSelect = { v -> actions.updateSettings { it.copy(chatStyle = v) } },
                    )
                    Spacer(Modifier.height(16.dp))
                    var scale by remember(s.textScale) { mutableFloatStateOf(s.textScale) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("A", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Slider(
                            value = scale,
                            onValueChange = { scale = it },
                            onValueChangeFinished = { actions.updateSettings { it.copy(textScale = scale) } },
                            valueRange = 0.8f..1.4f,
                            steps = 5,
                            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                        )
                        Text("A", fontSize = 22.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        stringResource(R.string.tamano_texto_muestra),
                        fontSize = (16 * scale).sp,
                        lineHeight = (22 * scale).sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SettingRow(
                        title = stringResource(R.string.colores_sistema),
                        subtitle = stringResource(R.string.colores_sistema_explicacion),
                        onClick = { actions.updateSettings { it.copy(dynamicColor = !it.dynamicColor) } },
                        trailing = { Switch(checked = s.dynamicColor, onCheckedChange = null) },
                    )
                }
            }

            SectionTitle(stringResource(R.string.ajustes_chats))
            SectionCard {
                SettingRow(
                    title = stringResource(R.string.entradas_salidas),
                    subtitle = stringResource(joinPartsLabel(s.joinParts)),
                    icon = Icons.AutoMirrored.Rounded.Login,
                    onClick = { joinParts = true },
                )
                SettingRow(
                    title = stringResource(R.string.enter_envia),
                    subtitle = stringResource(R.string.enter_envia_explicacion),
                    icon = Icons.AutoMirrored.Rounded.KeyboardReturn,
                    onClick = { actions.updateSettings { it.copy(enterSends = !it.enterSends) } },
                    trailing = { Switch(checked = s.enterSends, onCheckedChange = null) },
                )
            }

            SectionTitle(stringResource(R.string.avisos))
            SectionCard {
                if (state.notificationsBlocked && (s.notifyMentions || s.notifyPrivates)) {
                    SettingRow(
                        title = stringResource(R.string.avisos_apagados),
                        subtitle = stringResource(R.string.avisos_apagados_explicacion),
                        subtitleColor = MaterialTheme.colorScheme.error,
                        icon = Icons.Rounded.NotificationsOff,
                        onClick = { actions.allowNotifications() },
                    )
                }
                SettingRow(
                    title = stringResource(R.string.avisar_menciones),
                    subtitle = stringResource(R.string.avisar_menciones_explicacion),
                    icon = Icons.Rounded.AlternateEmail,
                    onClick = { actions.updateSettings { it.copy(notifyMentions = !it.notifyMentions) } },
                    trailing = { Switch(checked = s.notifyMentions, onCheckedChange = null) },
                )
                SettingRow(
                    title = stringResource(R.string.avisar_privados),
                    icon = Icons.Rounded.Forum,
                    onClick = { actions.updateSettings { it.copy(notifyPrivates = !it.notifyPrivates) } },
                    trailing = { Switch(checked = s.notifyPrivates, onCheckedChange = null) },
                )
                SettingRow(
                    title = stringResource(R.string.mantener_conexion),
                    subtitle = stringResource(R.string.mantener_conexion_explicacion),
                    icon = Icons.Rounded.Sync,
                    onClick = { actions.updateSettings { it.copy(keepConnected = !it.keepConnected) } },
                    trailing = { Switch(checked = s.keepConnected, onCheckedChange = null) },
                )
                if (s.keepConnected && state.batteryLimited) {
                    SettingRow(
                        title = stringResource(R.string.limite_bateria),
                        subtitle = stringResource(R.string.limite_bateria_explicacion),
                        icon = Icons.Rounded.BatterySaver,
                        onClick = { actions.removeBatteryLimit() },
                    )
                }
            }

            Text(
                stringResource(R.string.version_app, state.version),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(24.dp),
            )
        }
    }

    if (editNick) {
        TextDialog(
            title = stringResource(R.string.cambiar_apodo),
            initial = state.nick,
            label = stringResource(R.string.tu_apodo),
            clean = Nicks::clean,
            valid = { Nicks.valid(it) && it.length >= 2 },
            onConfirm = { editNick = false; actions.setNick(it) },
            onDismiss = { editNick = false },
        )
    }
    if (editAway) {
        TextDialog(
            title = stringResource(R.string.mensaje_ausencia),
            initial = s.awayMessage,
            label = stringResource(R.string.mensaje_ausencia_explicacion),
            clean = { it.take(120) },
            valid = { it.isNotBlank() },
            onConfirm = { text -> editAway = false; actions.updateSettings { it.copy(awayMessage = text.trim()) }; actions.setAway(true) },
            onDismiss = { editAway = false },
        )
    }
    if (joinParts) {
        AlertDialog(
            onDismissRequest = { joinParts = false },
            title = { Text(stringResource(R.string.entradas_salidas)) },
            text = {
                Column {
                    Text(stringResource(R.string.entradas_salidas_explicacion), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    for (mode in listOf(JoinPartMode.TALKERS, JoinPartMode.ALL, JoinPartMode.NONE)) {
                        Row(
                            Modifier.fillMaxWidth().selectable(selected = s.joinParts == mode, role = Role.RadioButton) {
                                actions.updateSettings { it.copy(joinParts = mode) }
                                joinParts = false
                            }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = s.joinParts == mode, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(joinPartsLabel(mode)), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { joinParts = false }) { Text(stringResource(R.string.cancelar)) } },
        )
    }
    networkSheet?.let { id ->
        val status = state.networks.firstOrNull { it.id == id }
        if (status == null) networkSheet = null
        else NetworkSheet(
            status = status,
            onConnect = { actions.connect(id) },
            onDisconnect = { actions.disconnect(id) },
            onConsole = { networkSheet = null; actions.openConsole(id) },
            onEdit = { networkSheet = null; actions.editNetwork(id) },
            onDismiss = { networkSheet = null },
        )
    }
}

private fun joinPartsLabel(mode: JoinPartMode): Int = when (mode) {
    JoinPartMode.ALL -> R.string.entradas_todas
    JoinPartMode.TALKERS -> R.string.entradas_hablantes
    JoinPartMode.NONE -> R.string.entradas_ninguna
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Choice(options: List<Pair<T, Int>>, selected: T, onSelect: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, (value, label) ->
            SegmentedButton(
                selected = value == selected,
                onClick = { onSelect(value) },
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
                label = { Text(stringResource(label), maxLines = 1) },
            )
        }
    }
}

/** Diálogo con un único campo de texto. */
@Composable
fun TextDialog(
    title: String,
    initial: String,
    label: String,
    clean: (String) -> String,
    valid: (String) -> Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = clean(it) },
                label = { Text(label) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(text) }, enabled = valid(text)) { Text(stringResource(R.string.guardar)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancelar)) } },
    )
}
