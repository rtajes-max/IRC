package es.rogertp.onda.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Person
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import es.rogertp.onda.R
import es.rogertp.onda.core.model.BufferId
import es.rogertp.onda.core.model.ChannelListState
import es.rogertp.onda.core.model.ChatSummary
import es.rogertp.onda.core.model.NetworkConfig
import es.rogertp.onda.core.model.NetworkStatus
import es.rogertp.onda.core.model.Settings
import es.rogertp.onda.ui.components.OndaLogo

enum class HomeTab(val label: Int, val icon: ImageVector) {
    CHATS(R.string.tab_chats, Icons.AutoMirrored.Rounded.Chat),
    EXPLORE(R.string.tab_explorar, Icons.Rounded.Explore),
    ME(R.string.tab_yo, Icons.Rounded.Person),
}

/** Todo lo que pintan las tres pestañas de inicio. */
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
    val unread: Int get() = chats.sumOf { if (it.muted) it.mentions else it.unread }
    val nick: String get() = networks.firstOrNull { it.nick.isNotEmpty() }?.nick ?: settings.nick
}

interface HomeActions {
    fun openChat(id: BufferId) {}
    fun newChat(network: String, target: String) {}
    fun openConsole(network: String) {}
    fun connect(network: String) {}
    fun disconnect(network: String) {}
    fun requestList(network: String) {}
    fun updateSettings(change: (Settings) -> Settings) {}
    fun setNick(nick: String) {}
    fun setAway(away: Boolean) {}
    fun addNetwork() {}
    fun editNetwork(id: String) {}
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
                        icon = { TabIcon(t, state.unread) },
                        label = { TabLabel(t, t == tab) },
                        colors = NavigationBarItemDefaults.colors(selectedTextColor = MaterialTheme.colorScheme.primary),
                        modifier = Modifier.testTag("tab-${t.name.lowercase()}"),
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
fun HomeRail(tab: HomeTab, unread: Int, onTab: (HomeTab) -> Unit, modifier: Modifier = Modifier) {
    NavigationRail(modifier = modifier, header = { OndaLogo(40.dp, Modifier.padding(vertical = 12.dp)) }) {
        for (t in HomeTab.entries) {
            NavigationRailItem(
                selected = t == tab,
                onClick = { onTab(t) },
                icon = { TabIcon(t, unread) },
                label = { TabLabel(t, t == tab) },
                colors = NavigationRailItemDefaults.colors(selectedTextColor = MaterialTheme.colorScheme.primary),
            )
        }
    }
}

/** El nombre de la pestaña; el de la elegida, más marcado, para que se vea de un vistazo dónde se está. */
@Composable
private fun TabLabel(tab: HomeTab, selected: Boolean) {
    Text(stringResource(tab.label), fontWeight = if (selected) FontWeight.SemiBold else null)
}

@Composable
private fun TabIcon(tab: HomeTab, unread: Int) {
    if (tab == HomeTab.CHATS && unread > 0) {
        BadgedBox(badge = { Badge { Text(if (unread > 99) "99+" else unread.toString()) } }) { Icon(tab.icon, null) }
    } else {
        Icon(tab.icon, null)
    }
}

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
            HomeTab.CHATS -> ChatsTab(state, actions, onExplore = { onTab(HomeTab.EXPLORE) }, modifier = modifier, selected = selected, logo = !withRail)
            HomeTab.EXPLORE -> ExploreTab(state, actions, modifier = modifier)
            HomeTab.ME -> MeTab(state, actions, modifier = modifier)
        }
    }
}
