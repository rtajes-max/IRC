package es.rogertp.onda.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import es.rogertp.onda.R
import es.rogertp.onda.core.irc.Formatting
import es.rogertp.onda.core.irc.Irc
import es.rogertp.onda.core.model.BufferKind
import es.rogertp.onda.core.model.ChannelListEntry
import es.rogertp.onda.core.model.ChannelListState
import es.rogertp.onda.core.model.ConnState
import es.rogertp.onda.ui.components.ChannelAvatar
import es.rogertp.onda.ui.components.EmptyState
import es.rogertp.onda.ui.components.SearchField
import kotlinx.coroutines.delay

private const val MAX_SHOWN = 300

/** Pestaña «Explorar»: los canales de la red, de más a menos gente, con buscador. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExploreTab(state: HomeState, actions: HomeActions, modifier: Modifier = Modifier) {
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val network = state.shown.firstOrNull { it.id == chosen }
        ?: state.shown.firstOrNull { it.state == ConnState.CONNECTED }
        ?: state.shown.firstOrNull()
    val list = network?.let { state.lists[it.id] } ?: ChannelListState()
    val connected = network?.state == ConnState.CONNECTED

    LaunchedEffect(network?.id, connected) {
        if (network != null && connected && list.at == 0L && !list.loading && list.error.isEmpty()) actions.requestList(network.id)
    }

    val joined = remember(state.chats, network?.id) {
        state.chats.filter { it.kind == BufferKind.CHANNEL && it.joined && it.id.network == network?.id }.map { it.id.key }.toSet()
    }
    val results = remember(list.channels, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) list.channels else list.channels.filter { it.name.lowercase().contains(q) || it.topic.lowercase().contains(q) }
    }

    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.tab_explorar), fontWeight = FontWeight.SemiBold) },
            actions = {
                if (network != null && connected && !list.loading) {
                    IconButton(onClick = { actions.requestList(network.id) }) { Icon(Icons.Rounded.Refresh, stringResource(R.string.actualizar_lista)) }
                }
            },
        )
        if (state.shown.size > 1) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                for (n in state.shown) {
                    FilterChip(selected = n.id == network?.id, onClick = { chosen = n.id }, label = { Text(n.name) })
                    Spacer(Modifier.width(8.dp))
                }
            }
            Spacer(Modifier.height(4.dp))
        }
        SearchField(query, { query = it }, stringResource(R.string.buscar_canales), Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                network == null -> EmptyState(stringResource(R.string.sin_redes), stringResource(R.string.sin_redes_explicacion), Modifier.align(Alignment.Center)) {
                    Button(onClick = { actions.addNetwork() }) { Text(stringResource(R.string.anadir_red)) }
                }
                !connected -> EmptyState(
                    stringResource(if (network.wanted) R.string.explorar_sin_conexion else R.string.desconectado_de, network.name),
                    stringResource(if (network.wanted) R.string.explorar_sin_conexion_explicacion else R.string.explorar_desconectado_explicacion),
                    Modifier.align(Alignment.Center),
                ) {
                    if (network.state == ConnState.CONNECTING) CircularProgressIndicator()
                    else Button(onClick = { actions.connect(network.id) }) { Text(stringResource(R.string.conectar)) }
                }
                list.error.isNotEmpty() -> EmptyState(stringResource(R.string.lista_error), list.error, Modifier.align(Alignment.Center)) {
                    Button(onClick = { actions.requestList(network.id) }) { Text(stringResource(R.string.reintentar)) }
                }
                list.loading && list.channels.isEmpty() -> Column(
                    Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Hay redes que no dan la lista a quien acaba de llegar: se dice cuánto falta y se pide sola.
                    val left = secondsUntil(list.retryAt)
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text(
                        when {
                            left > 0 -> stringResource(R.string.lista_espera, list.need, left)
                            list.received > 0 -> pluralStringResource(R.plurals.recibiendo_canales, list.received, list.received)
                            else -> stringResource(R.string.pidiendo_canales)
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("list-status"),
                    )
                }
                results.isEmpty() -> EmptyState(
                    stringResource(if (query.isBlank()) R.string.sin_canales else R.string.sin_resultados),
                    if (query.isBlank()) stringResource(R.string.sin_canales_explicacion) else stringResource(R.string.sin_resultados_explicacion, query.trim()),
                    Modifier.align(Alignment.Center),
                ) {
                    val name = query.trim().replace(" ", "")
                    if (name.isNotEmpty()) {
                        val channel = if (name.startsWith("#") || name.startsWith("&")) name else "#$name"
                        Button(onClick = { actions.newChat(network.id, channel) }) { Text(stringResource(R.string.crear_canal, channel)) }
                    }
                }
                else -> LazyColumn(Modifier.fillMaxSize().testTag("canales"), contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
                    items(if (results.size > MAX_SHOWN) results.subList(0, MAX_SHOWN) else results, key = { it.name }) { entry ->
                        ChannelRow(entry, Irc.lower(entry.name) in joined) { actions.newChat(network.id, entry.name) }
                    }
                    if (results.size > MAX_SHOWN) {
                        item(key = " mas") {
                            Text(
                                stringResource(R.string.lista_recortada, MAX_SHOWN, results.size),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(24.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Los segundos que faltan para un momento dado (ms), contados de uno en uno; 0 si ya ha pasado o no hay ninguno. */
@Composable
private fun secondsUntil(at: Long): Int {
    val left by produceState(secondsLeft(at), at) {
        while (true) {
            value = secondsLeft(at)
            if (value <= 0) break
            delay(1000)
        }
    }
    return left
}

private fun secondsLeft(at: Long): Int = if (at <= 0) 0 else ((at - System.currentTimeMillis() + 999) / 1000).coerceIn(0, 3600).toInt()

@Composable
private fun ChannelRow(entry: ChannelListEntry, joined: Boolean, onClick: () -> Unit) {
    val topic = remember(entry.topic) { Formatting.strip(entry.topic).trim() }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelAvatar(entry.name, 48.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (topic.isNotEmpty()) {
                Text(topic, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(horizontalAlignment = Alignment.End) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Group, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(entry.users.toString(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (joined) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(2.dp))
                    Text(stringResource(R.string.dentro), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}
