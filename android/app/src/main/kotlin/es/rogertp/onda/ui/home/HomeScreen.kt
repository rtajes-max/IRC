package es.rogertp.onda.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import es.rogertp.onda.R
import es.rogertp.onda.core.model.BufferId
import es.rogertp.onda.core.model.BufferKind
import es.rogertp.onda.core.model.ChannelListState
import es.rogertp.onda.core.model.ChatSummary
import es.rogertp.onda.core.model.ConnState
import es.rogertp.onda.core.model.NetworkConfig
import es.rogertp.onda.core.model.NetworkStatus
import es.rogertp.onda.core.model.Settings
import es.rogertp.onda.ui.components.OndaLogo
import es.rogertp.onda.ui.theme.Onda
import es.rogertp.onda.ui.theme.onMention

enum class HomeTab(val label: Int, val icon: ImageVector) {
    CHANNELS(R.string.tab_canales, Icons.Rounded.Tag),
    PRIVATES(R.string.tab_privados, Icons.AutoMirrored.Rounded.Chat),
    EXPLORE(R.string.tab_explorar, Icons.Rounded.Explore),
    ME(R.string.tab_yo, Icons.Rounded.Person),
    ;

    companion object {
        /** La pestaña en la que se lista un chat de ese tipo. */
        fun of(kind: BufferKind): HomeTab = if (kind == BufferKind.QUERY) PRIVATES else CHANNELS
    }
}

/** Todo lo que pintan las pestañas de inicio. */
@Immutable
data class HomeState(
    val chats: List<ChatSummary> = emptyList(),
    val networks: List<NetworkStatus> = emptyList(),
    val configs: List<NetworkConfig> = emptyList(),
    val settings: Settings = Settings(),
    val lists: Map<String, ChannelListState> = emptyMap(),
    val version: String = "",
    /** Hora actual; se pasa para que las capturas de prueba salgan siempre igual. */
    val now: Long = System.currentTimeMillis(),
    /** Android no deja enseñar avisos (falta el permiso o están apagados en los ajustes del sistema). */
    val notificationsBlocked: Boolean = false,
    /** El ahorro de batería puede cortar la conexión con la pantalla apagada. */
    val batteryLimited: Boolean = false,
) {
    /**
     * Las redes que están a la vista: todas menos las apartadas (las que se dejaron al pasar a otra). Son las que
     * salen en las listas de chats, en «Explorar» y al abrir un chat nuevo; en «Redes» salen todas.
     */
    val shown: List<NetworkStatus> by lazy { networks.filter { !it.aside } }

    val nick: String get() = (shown.firstOrNull { it.state == ConnState.CONNECTED && it.nick.isNotEmpty() } ?: shown.firstOrNull { it.nick.isNotEmpty() })?.nick ?: settings.nick

    /** Tus canales, siempre en el mismo orden (por red y nombre): así no cambian de sitio con cada mensaje. */
    val channels: List<ChatSummary> by lazy {
        chats.filter { it.kind == BufferKind.CHANNEL }.sortedWith(compareBy({ it.networkName.lowercase() }, { it.title.trimStart('#', '&', '+', '!').lowercase() }))
    }

    /** Tus privados, el más reciente arriba. */
    val privates: List<ChatSummary> by lazy { chats.filter { it.kind == BufferKind.QUERY } }

    /** Veces que te han nombrado en canales sin que lo hayas visto. */
    val channelMentions: Int get() = channels.sumOf { it.mentions }

    /** Hay mensajes sin leer en algún canal que no está silenciado. */
    val channelNews: Boolean get() = channels.any { !it.muted && it.unread > 0 }

    /** Mensajes privados sin leer. */
    val privateUnread: Int get() = privates.sumOf { if (it.muted) 0 else it.unread }
}

interface HomeActions {
    fun openChat(id: BufferId) {}
    fun newChat(network: String, target: String) {}
    fun openConsole(network: String) {}
    /** Conecta esta red sin soltar las que ya estén en marcha. */
    fun connect(network: String) {}
    fun disconnect(network: String) {}

    /** Cambia a esta red: sale de las que estén en marcha y entra en ella. */
    fun switchNetwork(network: String) {}
    fun requestList(network: String) {}
    fun updateSettings(change: (Settings) -> Settings) {}
    fun setNick(nick: String) {}
    fun setAway(away: Boolean) {}
    fun addNetwork() {}
    fun editNetwork(id: String) {}
    fun removeNetwork(id: String) {}

    /** Pide el estado de operador de red con los datos guardados en esa red. */
    fun requestOper(network: String) {}

    /** Renuncia al estado de operador de red en esta conexión. */
    fun dropOper(network: String) {}

    /** Da de alta el certificado de la red en la cuenta con la que se ha entrado, para entrar con él las próximas veces. */
    fun enrollCert(network: String) {}

    /** Abre «Tu perfil»: la identidad (apodo, ident, nombre real…) y las redes. */
    fun openProfile() {}

    /** Corta y vuelve a conectar, para estrenar el ident o el nombre real nuevos. */
    fun reconnect() {}
    fun setMuted(id: BufferId, muted: Boolean) {}
    fun closeChat(id: BufferId) {}
    fun allowNotifications() {}
    fun removeBatteryLimit() {}
}

object NoHomeActions : HomeActions

/** Inicio en un móvil: la pestaña elegida y la barra inferior. */
@Composable
fun HomeScreen(
    state: HomeState,
    actions: HomeActions,
    tab: HomeTab,
    onTab: (HomeTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            NavigationBar {
                for (t in HomeTab.entries) {
                    NavigationBarItem(
                        selected = t == tab,
                        onClick = { onTab(t) },
                        icon = { TabIcon(t, state) },
                        label = { TabLabel(t, t == tab) },
                        colors = NavigationBarItemDefaults.colors(selectedTextColor = MaterialTheme.colorScheme.primary),
                        modifier = Modifier.testTag("tab-${t.name.lowercase()}").announcing(tabAnnouncement(t, state)),
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            HomeTabContent(tab, state, actions, onTab)
        }
    }
}

/** La barra lateral de las tabletas. */
@Composable
fun HomeRail(tab: HomeTab, state: HomeState, onTab: (HomeTab) -> Unit, modifier: Modifier = Modifier) {
    NavigationRail(modifier = modifier, header = { OndaLogo(40.dp, Modifier.padding(vertical = 12.dp)) }) {
        for (t in HomeTab.entries) {
            NavigationRailItem(
                selected = t == tab,
                onClick = { onTab(t) },
                icon = { TabIcon(t, state) },
                label = { TabLabel(t, t == tab) },
                colors = NavigationRailItemDefaults.colors(selectedTextColor = MaterialTheme.colorScheme.primary),
                modifier = Modifier.testTag("tab-${t.name.lowercase()}").announcing(tabAnnouncement(t, state)),
            )
        }
    }
}

/** El nombre de la pestaña; el de la elegida, más marcado, para que se vea de un vistazo dónde se está. */
@Composable
private fun TabLabel(tab: HomeTab, selected: Boolean) {
    Text(stringResource(tab.label), fontWeight = if (selected) FontWeight.SemiBold else null)
}

/**
 * El icono de la pestaña con lo que hay pendiente. Un número es algo dirigido a ti (privados sin leer, veces que
 * te han nombrado en un canal); un punto, que hay conversación nueva en tus canales.
 */
@Composable
private fun TabIcon(tab: HomeTab, state: HomeState) {
    when (tab) {
        HomeTab.PRIVATES -> {
            val n = state.privateUnread
            if (n == 0) Icon(tab.icon, null) else BadgedBox(badge = { Badge { Text(count(n)) } }) { Icon(tab.icon, null) }
        }
        HomeTab.CHANNELS -> {
            val n = state.channelMentions
            when {
                n > 0 -> BadgedBox(badge = { Badge(containerColor = Onda.colors.mention, contentColor = Onda.colors.onMention) { Text(count(n)) } }) { Icon(tab.icon, null) }
                state.channelNews -> BadgedBox(badge = { Badge(containerColor = MaterialTheme.colorScheme.primary) }) { Icon(tab.icon, null) }
                else -> Icon(tab.icon, null)
            }
        }
        else -> Icon(tab.icon, null)
    }
}

/**
 * Lo mismo que cuenta el globo, con palabras, para quien usa un lector de pantalla: «Privados, 2 mensajes
 * privados sin leer». Va en la pestaña entera porque la barra no deja hablar al icono cuando hay etiqueta.
 * Null si no hay nada pendiente (entonces basta el nombre de la pestaña).
 */
@Composable
private fun tabAnnouncement(tab: HomeTab, state: HomeState): String? {
    val pending = when (tab) {
        HomeTab.PRIVATES -> state.privateUnread.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.privados_pendientes, it, it) }
        HomeTab.CHANNELS -> when {
            state.channelMentions > 0 -> pluralStringResource(R.plurals.menciones_pendientes, state.channelMentions, state.channelMentions)
            state.channelNews -> stringResource(R.string.hay_mensajes_nuevos)
            else -> null
        }
        else -> null
    } ?: return null
    return stringResource(tab.label) + ", " + pending
}

private fun Modifier.announcing(text: String?): Modifier = if (text == null) this else semantics { contentDescription = text }

private fun count(n: Int): String = if (n > 99) "99+" else n.toString()

@Composable
fun HomeTabContent(
    tab: HomeTab,
    state: HomeState,
    actions: HomeActions,
    onTab: (HomeTab) -> Unit,
    modifier: Modifier = Modifier,
    selected: BufferId? = null,
    /** Hay barra lateral (tabletas y móviles apaisados): el logotipo ya está en ella. */
    withRail: Boolean = false,
) {
    // Cada pestaña recuerda dónde estaba (lista, búsqueda…) aunque se pase por las otras.
    val holder = rememberSaveableStateHolder()
    holder.SaveableStateProvider(tab.name) {
        when (tab) {
            HomeTab.CHANNELS -> ChatsTab(state, actions, BufferKind.CHANNEL, onExplore = { onTab(HomeTab.EXPLORE) }, modifier = modifier, selected = selected, logo = !withRail)
            HomeTab.PRIVATES -> ChatsTab(state, actions, BufferKind.QUERY, onExplore = { onTab(HomeTab.EXPLORE) }, modifier = modifier, selected = selected, logo = !withRail)
            HomeTab.EXPLORE -> ExploreTab(state, actions, modifier = modifier)
            HomeTab.ME -> MeTab(state, actions, modifier = modifier)
        }
    }
}
