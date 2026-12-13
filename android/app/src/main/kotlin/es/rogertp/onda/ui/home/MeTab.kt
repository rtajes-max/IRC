package es.rogertp.onda.ui.home

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.SwapHoriz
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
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
import es.rogertp.onda.core.model.ThemeMode
import es.rogertp.onda.ui.components.NickAvatar
import es.rogertp.onda.ui.components.SectionCard
import es.rogertp.onda.ui.components.SectionTitle
import es.rogertp.onda.ui.components.SettingRow
import es.rogertp.onda.ui.components.StatusDot

/** Pestaña «Yo»: tu apodo (al tocarlo, tu perfil), tu estado, tus redes y los ajustes, todo a la vista. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeTab(state: HomeState, actions: HomeActions, modifier: Modifier = Modifier) {
    val s = state.settings
    var editAway by rememberSaveable { mutableStateOf(false) }
    var joinParts by rememberSaveable { mutableStateOf(false) }
    var networkSheet by rememberSaveable { mutableStateOf<String?>(null) }
    val away = state.networks.any { it.away }
    val online = state.networks.count { it.state == ConnState.CONNECTED }

    Column(modifier.fillMaxSize()) {
        TopAppBar(title = { Text(stringResource(R.string.tab_yo), fontWeight = FontWeight.SemiBold) })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            // Todo el bloque (el círculo, el apodo y el lápiz) es un solo botón: lleva a «Tu perfil».
            Row(
                Modifier
                    .padding(horizontal = 12.dp)
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .clickable(onClickLabel = stringResource(R.string.editar_perfil), role = Role.Button) { actions.openProfile() }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("perfil"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NickAvatar(state.nick.ifEmpty { "?" }, 72.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(state.nick, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        when {
                            // Desconectado porque así lo ha querido, o sin conexión a su pesar.
                            online == 0 -> stringResource(if (state.networks.none { it.wanted }) R.string.estado_desconectado else R.string.sin_conexion)
                            away -> stringResource(R.string.estado_ausente)
                            else -> stringResource(R.string.estado_disponible)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(stringResource(R.string.editar_perfil_pista), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.width(8.dp))
                Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Edit, null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(20.dp))
                }
            }

            Spacer(Modifier.height(8.dp))
            SectionCard {
                SettingRow(
                    title = stringResource(R.string.ausente_titulo),
                    subtitle = if (away) s.awayMessage else stringResource(R.string.ausente_explicacion),
                    onClick = { actions.setAway(!away) },
                    checked = away,
                )
                if (away) SettingRow(title = stringResource(R.string.cambiar_mensaje_ausencia), onClick = { editAway = true }, trailing = { Icon(Icons.Rounded.ChevronRight, null) })
            }

            SectionTitle(stringResource(R.string.redes))
            NetworksCard(state, actions, onNetwork = { networkSheet = it })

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
                        checked = s.dynamicColor,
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
                    checked = s.enterSends,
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
                    checked = s.notifyMentions,
                )
                SettingRow(
                    title = stringResource(R.string.avisar_privados),
                    icon = Icons.Rounded.Forum,
                    onClick = { actions.updateSettings { it.copy(notifyPrivates = !it.notifyPrivates) } },
                    checked = s.notifyPrivates,
                )
                SettingRow(
                    title = stringResource(R.string.mantener_conexion),
                    subtitle = stringResource(R.string.mantener_conexion_explicacion),
                    icon = Icons.Rounded.Sync,
                    onClick = { actions.updateSettings { it.copy(keepConnected = !it.keepConnected) } },
                    checked = s.keepConnected,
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
    networkSheet?.let { id -> NetworkSheet(id, state, actions, onDismiss = { networkSheet = null }) }
}

/**
 * Tus redes, cada una con su estado (primero las que están a la vista; debajo, las que se dejaron al cambiar),
 * y la fila para cambiar a otra, de la lista de redes conocidas o escrita a mano.
 */
@Composable
fun NetworksCard(state: HomeState, actions: HomeActions, onNetwork: (String) -> Unit, modifier: Modifier = Modifier) {
    SectionCard(modifier) {
        for (n in state.networks.sortedBy { it.aside }) {
            val failed = n.error.isNotEmpty() && n.state == ConnState.DISCONNECTED
            SettingRow(
                title = n.name,
                subtitle = if (failed) n.error else networkStateText(n),
                subtitleColor = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = { onNetwork(n.id) },
                leading = { StatusDot(n.state, Modifier.padding(horizontal = 6.dp)) },
                trailing = { Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            )
        }
        SettingRow(
            title = stringResource(if (state.networks.isEmpty()) R.string.anadir_red else R.string.cambiar_de_red),
            subtitle = stringResource(if (state.networks.isEmpty()) R.string.anadir_red_explicacion else R.string.cambiar_de_red_explicacion),
            icon = if (state.networks.isEmpty()) Icons.Rounded.Add else Icons.Rounded.SwapHoriz,
            onClick = { actions.addNetwork() },
            modifier = Modifier.testTag("anadir-red"),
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

/**
 * Diálogo con un único campo de texto. El teclado sale solo, con el cursor al final de lo que ya había.
 * [error] devuelve por qué no vale lo escrito (o null si vale): se enseña bajo el campo y no deja guardar.
 */
@Composable
fun TextDialog(
    title: String,
    initial: String,
    label: String,
    clean: (String) -> String,
    valid: (String) -> Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    explanation: String? = null,
    placeholder: String? = null,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
    error: @Composable (String) -> String? = { null },
) {
    // Se abre con el cursor al final de lo que ya había, listo para corregir o seguir escribiendo.
    val field = rememberTextFieldState(initial)
    val focus = remember { FocusRequester() }
    val cleanNow by rememberUpdatedState(clean)
    val cleaner = remember { InputTransformation { cleaned { cleanNow(it) } } }
    val text = field.text.toString()
    val problem = error(text)
    val ok = problem == null && valid(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                if (explanation != null) {
                    Text(explanation, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(12.dp))
                }
                OutlinedTextField(
                    state = field,
                    label = { Text(label) },
                    placeholder = placeholder?.let { { Text(it) } },
                    isError = problem != null,
                    supportingText = problem?.let { { Text(it) } },
                    inputTransformation = cleaner,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(capitalization = capitalization, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    onKeyboardAction = { if (ok) onConfirm(field.text.toString()) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("campo"),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(field.text.toString()) }, enabled = ok, modifier = Modifier.testTag("guardar")) { Text(stringResource(R.string.guardar)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancelar)) } },
    )
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() }.getOrNull() }
}

/**
 * Lo que se teclea o se pega pasa por [clean] antes de quedarse en el campo (letras que el servidor no
 * admite, largo máximo…), y el cursor sigue donde iba en vez de saltar al final.
 */
private fun TextFieldBuffer.cleaned(clean: (String) -> String) {
    val typed = asCharSequence().toString()
    val text = clean(typed)
    if (text == typed) return
    val cursor = clean(typed.substring(0, selection.end.coerceIn(0, typed.length))).length
    replace(0, length, text)
    selection = TextRange(cursor.coerceAtMost(text.length))
}
