package es.rogertp.onda.ui.profile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import es.rogertp.onda.R
import es.rogertp.onda.core.model.ConnState
import es.rogertp.onda.core.model.Identity
import es.rogertp.onda.core.model.Nicks
import es.rogertp.onda.ui.components.NickAvatar
import es.rogertp.onda.ui.components.SectionCard
import es.rogertp.onda.ui.components.SectionTitle
import es.rogertp.onda.ui.components.SettingRow
import es.rogertp.onda.ui.home.HomeActions
import es.rogertp.onda.ui.home.HomeState
import es.rogertp.onda.ui.home.NetworkSheet
import es.rogertp.onda.ui.home.NetworksCard
import es.rogertp.onda.ui.home.TextDialog

/** Los datos de la identidad que se pueden cambiar. */
enum class ProfileField { NICK, ALT_NICK, IDENT, REALNAME, QUIT }

/**
 * «Tu perfil»: quién eres en el chat (apodo, apodo alternativo, ident, nombre real y mensaje al salir) y a qué
 * redes te conectas. Se llega tocando tu círculo en «Yo». Cada dato se cambia en su propio diálogo y queda
 * guardado al momento; el ident y el nombre real viajan al conectar, así que se ofrece reconectar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    state: HomeState,
    actions: HomeActions,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    initialEdit: ProfileField? = null,
    initialReconnect: Boolean = false,
) {
    val s = state.settings
    var editing by rememberSaveable { mutableStateOf(initialEdit) }
    var reconnect by rememberSaveable { mutableStateOf(initialReconnect) }
    var networkSheet by rememberSaveable { mutableStateOf<String?>(null) }
    // Hay alguna conexión en marcha: lo que solo se manda al conectar no se verá hasta la siguiente.
    val live = state.networks.any { it.state != ConnState.DISCONNECTED }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.tu_perfil), fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.volver)) } },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).testTag("perfil-pantalla")) {
            // Así te ven los demás al mirar tu ficha: el círculo con tu inicial, el apodo y el nombre real.
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                NickAvatar(s.nick.ifEmpty { "?" }, 88.dp)
                Spacer(Modifier.height(12.dp))
                Text(s.nick, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${s.realname.ifBlank { s.nick }} · ${s.username.ifBlank { Identity.DEFAULT_USER }}@…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            SectionTitle(stringResource(R.string.identidad))
            SectionCard {
                Field(Icons.Rounded.Person, R.string.apodo, s.nick, "fila-apodo") { editing = ProfileField.NICK }
                for (n in state.networks) {
                    if (n.pendingNick.isNotEmpty() && n.state == ConnState.CONNECTED) Note(stringResource(R.string.apodo_pendiente, n.name, n.nick, n.pendingNick))
                }
                Field(
                    Icons.Rounded.PersonOutline,
                    R.string.apodo_alternativo,
                    s.altNick.ifEmpty { stringResource(R.string.apodo_alternativo_auto, s.nick) },
                    "fila-alternativo",
                ) { editing = ProfileField.ALT_NICK }
                Field(Icons.Rounded.AlternateEmail, R.string.ident, s.username.ifBlank { Identity.DEFAULT_USER }, "fila-ident") { editing = ProfileField.IDENT }
                Field(Icons.Rounded.Badge, R.string.nombre_real, s.realname.ifBlank { stringResource(R.string.nombre_real_vacio) }, "fila-nombre") { editing = ProfileField.REALNAME }
                Field(Icons.AutoMirrored.Rounded.Logout, R.string.mensaje_salida, s.quitMessage.ifBlank { stringResource(R.string.mensaje_salida_vacio) }, "fila-salida") { editing = ProfileField.QUIT }
            }

            if (reconnect && live) {
                // Sale debajo de lo que se acaba de cambiar; en pantallas bajas podría quedar fuera de la vista.
                val bring = remember { BringIntoViewRequester() }
                LaunchedEffect(Unit) {
                    withFrameNanos { }
                    bring.bringIntoView()
                }
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).fillMaxWidth().bringIntoViewRequester(bring).testTag("reconectar"),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(stringResource(R.string.reconectar_titulo), style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        Text(stringResource(R.string.reconectar_explicacion), style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { reconnect = false; actions.reconnect() }, modifier = Modifier.align(Alignment.End)) {
                            Text(stringResource(R.string.reconectar_ahora))
                        }
                    }
                }
            }

            SectionTitle(stringResource(R.string.redes))
            NetworksCard(state, actions, onNetwork = { networkSheet = it })
            Spacer(Modifier.height(32.dp))
        }
    }

    when (editing) {
        ProfileField.NICK -> TextDialog(
            title = stringResource(R.string.apodo),
            initial = s.nick,
            label = stringResource(R.string.apodo),
            explanation = stringResource(R.string.apodo_explicacion),
            clean = Nicks::clean,
            valid = { Nicks.valid(it) && it.length >= 2 },
            onConfirm = { editing = null; actions.setNick(it) },
            onDismiss = { editing = null },
        )
        ProfileField.ALT_NICK -> TextDialog(
            title = stringResource(R.string.apodo_alternativo),
            initial = s.altNick,
            label = stringResource(R.string.apodo_alternativo),
            explanation = stringResource(R.string.apodo_alternativo_explicacion),
            placeholder = s.nick + "_",
            clean = Nicks::clean,
            // Vacío vale: entonces Onda prueba con tu apodo y una raya detrás.
            valid = { it.isEmpty() || (Nicks.valid(it) && it.length >= 2) },
            error = { if (it.isNotEmpty() && Nicks.same(it, s.nick)) stringResource(R.string.apodo_alternativo_igual) else null },
            onConfirm = { v -> editing = null; actions.updateSettings { it.copy(altNick = v) } },
            onDismiss = { editing = null },
        )
        ProfileField.IDENT -> TextDialog(
            title = stringResource(R.string.ident),
            initial = s.username,
            label = stringResource(R.string.ident),
            explanation = stringResource(R.string.ident_explicacion),
            clean = Identity::cleanUser,
            valid = { it.isNotEmpty() },
            onConfirm = { v ->
                editing = null
                if (v != s.username) {
                    actions.updateSettings { it.copy(username = v) }
                    reconnect = live
                }
            },
            onDismiss = { editing = null },
        )
        ProfileField.REALNAME -> TextDialog(
            title = stringResource(R.string.nombre_real),
            initial = s.realname,
            label = stringResource(R.string.nombre_real),
            explanation = stringResource(R.string.nombre_real_explicacion),
            capitalization = KeyboardCapitalization.Words,
            clean = { Identity.cleanText(it, Identity.REALNAME_MAX) },
            valid = { true },
            onConfirm = { v ->
                editing = null
                val text = v.trim()
                if (text != s.realname) {
                    actions.updateSettings { it.copy(realname = text) }
                    reconnect = live
                }
            },
            onDismiss = { editing = null },
        )
        ProfileField.QUIT -> TextDialog(
            title = stringResource(R.string.mensaje_salida),
            initial = s.quitMessage,
            label = stringResource(R.string.mensaje_salida),
            explanation = stringResource(R.string.mensaje_salida_explicacion),
            capitalization = KeyboardCapitalization.Sentences,
            clean = { Identity.cleanText(it, Identity.QUIT_MAX) },
            valid = { true },
            onConfirm = { v -> editing = null; actions.updateSettings { it.copy(quitMessage = v.trim()) } },
            onDismiss = { editing = null },
        )
        null -> Unit
    }
    networkSheet?.let { id -> NetworkSheet(id, state, actions, onDismiss = { networkSheet = null }) }
}

/** Un dato de la identidad: qué es, cuánto vale ahora y, al tocarlo, el diálogo para cambiarlo. */
@Composable
private fun Field(icon: ImageVector, label: Int, value: String, tag: String, onClick: () -> Unit) {
    SettingRow(
        title = stringResource(label),
        subtitle = value,
        icon = icon,
        onClick = onClick,
        trailing = { Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        modifier = Modifier.testTag(tag),
    )
}

/** Una aclaración dentro del bloque, alineada con el texto de las filas. */
@Composable
private fun Note(text: String) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
        Icon(Icons.Rounded.Info, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
