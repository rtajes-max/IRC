package es.rogertp.onda.ui.welcome

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NoEncryption
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import es.rogertp.onda.R
import es.rogertp.onda.core.model.Catalog
import es.rogertp.onda.core.model.NetworkConfig
import es.rogertp.onda.core.model.Nicks
import es.rogertp.onda.ui.components.OndaLogo
import es.rogertp.onda.ui.network.NetworkEditorScreen
import es.rogertp.onda.ui.sheets.CatalogRow
import es.rogertp.onda.ui.sheets.NetworkPickerSheet
import es.rogertp.onda.ui.util.appLocale
import java.text.NumberFormat
import kotlinx.serialization.json.Json

/**
 * Lo primero que se ve al estrenar la app, y lo único que hace falta para empezar: elegir un apodo y elegir la red
 * a la que conectarse. Las redes más a mano están a la vista (la de casa ya marcada, para quien solo quiera
 * entrar); el resto del catálogo y «otra red» están a un toque. El botón de conectar no se mueve de abajo.
 *
 * [initialHost] es el servidor de la red marcada de entrada (para las capturas de las pruebas).
 */
@Composable
fun WelcomeScreen(
    onStart: (nick: String, network: NetworkConfig) -> Unit,
    modifier: Modifier = Modifier,
    initialNick: String = "",
    initialPicker: Boolean = false,
    initialHost: String = Catalog.ROGERNET.host,
) {
    var nick by rememberSaveable { mutableStateOf(initialNick) }
    // La red elegida: el servidor de una del catálogo o, si está vacío, la escrita a mano.
    var choice by rememberSaveable { mutableStateOf(initialHost) }
    // Una red del catálogo elegida de la lista completa: se queda a la vista junto a las de siempre.
    var extraHost by rememberSaveable { mutableStateOf(if (Catalog.featured().any { it.host.equals(initialHost, ignoreCase = true) }) "" else initialHost) }
    // La red escrita a mano, guardada como texto para que sobreviva a un giro de pantalla.
    var writtenJson by rememberSaveable { mutableStateOf("") }
    var picking by rememberSaveable { mutableStateOf(initialPicker) }
    var writing by rememberSaveable { mutableStateOf(false) }

    val written = remember(writtenJson) {
        if (writtenJson.isEmpty()) null else runCatching { Json.decodeFromString(NetworkConfig.serializer(), writtenJson) }.getOrNull()
    }
    val featured = remember { Catalog.featured() }
    val rows = remember(extraHost) {
        val extra = if (extraHost.isEmpty()) null else Catalog.byHost(extraHost)
        if (extra != null && featured.none { it === extra }) listOf(extra) + featured else featured
    }
    val network = remember(choice, written) { if (choice.isEmpty()) written else Catalog.byHost(choice)?.let { Catalog.config(it) } }
    val ready = Nicks.valid(nick) && nick.length >= 2 && network != null

    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current

    if (writing) {
        BackHandler { writing = false }
        NetworkEditorScreen(
            initial = written,
            takenIds = emptyList(),
            onSave = {
                writtenJson = Json.encodeToString(NetworkConfig.serializer(), it)
                choice = ""
                writing = false
            },
            onBack = { writing = false },
            modifier = modifier,
        )
        return
    }

    fun start() {
        val chosen = network
        if (!ready || chosen == null) return
        keyboard?.hide()
        onStart(nick, chosen)
    }

    val locale = appLocale()
    val numbers = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    val colors = MaterialTheme.colorScheme

    Surface(modifier.fillMaxSize(), color = colors.surface) {
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(
                Modifier
                    .weight(1f)
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(top = 20.dp, bottom = 12.dp),
            ) {
                Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    OndaLogo(56.dp)
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.bienvenida_lema), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(20.dp))

                // 1. El apodo.
                OutlinedTextField(
                    value = nick,
                    onValueChange = { nick = Nicks.clean(it) },
                    label = { Text(stringResource(R.string.tu_apodo)) },
                    supportingText = { Text(stringResource(R.string.tu_apodo_explicacion)) },
                    leadingIcon = { Icon(Icons.Rounded.Person, null) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.large,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    // «Hecho» solo guarda el teclado: así queda a la vista la lista de redes antes de conectar.
                    keyboardActions = KeyboardActions(onDone = { keyboard?.hide(); focus.clearFocus() }),
                    modifier = Modifier.fillMaxWidth().testTag("apodo"),
                )

                // 2. La red.
                Text(
                    stringResource(R.string.elige_red),
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.primary,
                    modifier = Modifier.padding(start = 4.dp, top = 10.dp, bottom = 8.dp).semantics { heading() },
                )
                Surface(color = colors.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
                    Column {
                        Column(Modifier.selectableGroup()) {
                            if (written != null) {
                                WrittenRow(written, selected = choice.isEmpty(), onSelect = { choice = "" })
                            }
                            for (net in rows) {
                                val selected = net.host.equals(choice, ignoreCase = true)
                                CatalogRow(
                                    net,
                                    numbers,
                                    Modifier
                                        .fillMaxWidth()
                                        .selectable(selected = selected, role = Role.RadioButton, onClick = { choice = net.host })
                                        .background(if (selected) colors.surfaceContainerHighest else Color.Transparent)
                                        .padding(start = 4.dp, end = 16.dp, top = 9.dp, bottom = 9.dp)
                                        .testTag("red-" + net.host),
                                    leading = { RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(horizontal = 12.dp)) },
                                )
                            }
                        }
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = colors.outlineVariant)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                            TextButton(onClick = { picking = true }, modifier = Modifier.weight(1f).testTag("todas-las-redes")) {
                                Icon(Icons.Rounded.Search, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.todas_las_redes), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(onClick = { writing = true }, modifier = Modifier.weight(1f).testTag("otra-red")) {
                                Icon(Icons.Rounded.Edit, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.otra_red), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                Text(
                    stringResource(R.string.bienvenida_nota),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp).padding(top = 12.dp),
                )
            }

            // El botón, siempre a la vista (también con el teclado abierto), dice a dónde se va a entrar y cómo.
            HorizontalDivider(color = colors.outlineVariant)
            Column(
                Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(horizontal = 20.dp).padding(top = 10.dp, bottom = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Button(
                    onClick = ::start,
                    enabled = ready,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth().height(54.dp).testTag("empezar"),
                ) {
                    Text(stringResource(R.string.conectar), style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (ready && network != null) {
                        // Si la red elegida no cifra la conexión (el candado tachado de la lista), se dice aquí con palabras.
                        stringResource(if (network.tls) R.string.bienvenida_resumen else R.string.bienvenida_resumen_sin_cifrar, network.name, nick)
                    } else {
                        stringResource(R.string.bienvenida_falta_apodo)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("resumen"),
                )
            }
        }
    }

    if (picking) {
        NetworkPickerSheet(
            onPick = { net ->
                choice = net.host
                if (featured.none { it === net }) extraHost = net.host
                picking = false
            },
            onCustom = { picking = false; writing = true },
            onDismiss = { picking = false },
        )
    }
}

/** La red escrita a mano, en la lista de la bienvenida: su nombre y a qué servidor va. */
@Composable
private fun WrittenRow(net: NetworkConfig, selected: Boolean, onSelect: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .background(if (selected) colors.surfaceContainerHighest else Color.Transparent)
            .padding(start = 4.dp, end = 16.dp, top = 9.dp, bottom = 9.dp)
            .testTag("red-escrita"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(horizontal = 12.dp))
        Column(Modifier.weight(1f)) {
            Text(net.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                (if (net.name == net.host) stringResource(R.string.red_escrita) else net.host) + " · " + stringResource(if (net.tls) R.string.cifrada_corto else R.string.sin_cifrar),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        if (net.tls) {
            Icon(Icons.Rounded.Lock, stringResource(R.string.conexion_cifrada), tint = colors.outline, modifier = Modifier.size(18.dp))
        } else {
            Icon(Icons.Rounded.NoEncryption, stringResource(R.string.conexion_sin_cifrar), tint = colors.error, modifier = Modifier.size(18.dp))
        }
    }
}
