package es.rogertp.onda.ui.nav

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import es.rogertp.onda.R
import es.rogertp.onda.core.engine.ChatEngine
import es.rogertp.onda.core.engine.EngineEvent
import es.rogertp.onda.core.model.AppConfig
import es.rogertp.onda.core.model.BufferId
import es.rogertp.onda.core.model.BufferKind
import es.rogertp.onda.core.model.Catalog
import es.rogertp.onda.core.model.ChatSummary
import es.rogertp.onda.core.model.NetworkConfig
import es.rogertp.onda.core.model.Settings
import es.rogertp.onda.ui.chat.ChatActions
import es.rogertp.onda.ui.chat.ChatScreen
import es.rogertp.onda.ui.chat.ChatSheet
import es.rogertp.onda.ui.components.EmptyState
import es.rogertp.onda.ui.components.OndaLogo
import es.rogertp.onda.ui.home.HomeActions
import es.rogertp.onda.ui.home.HomeRail
import es.rogertp.onda.ui.home.HomeScreen
import es.rogertp.onda.ui.home.HomeState
import es.rogertp.onda.ui.home.HomeTab
import es.rogertp.onda.ui.home.HomeTabContent
import es.rogertp.onda.ui.network.CertTools
import es.rogertp.onda.ui.network.NetworkEditorScreen
import es.rogertp.onda.ui.profile.ProfileScreen
import es.rogertp.onda.ui.sheets.NetworkPickerSheet
import es.rogertp.onda.ui.theme.OndaTheme
import es.rogertp.onda.ui.welcome.WelcomeScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Ancho a partir del cual hay sitio para la barra lateral en vez de la inferior. */
private val RAIL_WIDTH = 600.dp

/** Ancho y alto a partir de los cuales caben la lista de chats y la conversación a la vez (tabletas). */
private val TWO_PANE_WIDTH = 840.dp
private val TWO_PANE_HEIGHT = 480.dp

/** Dónde está el usuario dentro de la app. */
private sealed interface Dest {
    val depth: Int
    val key: String

    data object Home : Dest {
        override val depth = 0
        override val key = "inicio"
    }

    data class Chat(val id: BufferId) : Dest {
        override val depth = 1
        override val key = "chat:$id"
    }

    /** «Tu perfil»: la identidad y las redes. */
    data object Profile : Dest {
        override val depth = 2
        override val key = "perfil"
    }

    /** [network] vacío = red nueva. */
    data class Editor(val network: String) : Dest {
        override val depth = 3
        override val key = "red:$network"
    }
}

/** La pestaña en la que se lista el chat [id]: los canales en una y los privados en otra (la consola, en ninguna). */
private fun tabOf(id: BufferId, chats: List<ChatSummary>): HomeTab? {
    if (id.isStatus) return null
    val kind = chats.firstOrNull { it.id == id }?.kind ?: if ((id.key.firstOrNull() ?: ' ') in "#&+!") BufferKind.CHANNEL else BufferKind.QUERY
    return HomeTab.of(kind)
}

/**
 * La app entera: bienvenida la primera vez y, después, los chats. En móviles se ve una pantalla cada vez;
 * en tabletas, la lista y la conversación a la vez.
 */
@Composable
fun OndaRoot(
    engine: ChatEngine,
    version: String,
    openRequest: MutableStateFlow<BufferId?>,
    onDark: (Boolean) -> Unit = {},
) {
    val loaded by engine.loaded.collectAsStateWithLifecycle()
    val config by engine.config.collectAsStateWithLifecycle()
    OndaTheme(config.settings.theme, config.settings.dynamicColor) {
        val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
        LaunchedEffect(dark) { onDark(dark) }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            if (loaded) {
                Crossfade(config.onboarded, animationSpec = tween(250), label = "arranque") { onboarded ->
                    if (onboarded) {
                        Main(engine, config, version, openRequest)
                    } else {
                        WelcomeScreen(onStart = { nick, network -> engine.completeOnboarding(nick, network) })
                    }
                }
            }
        }
    }
}

@Composable
private fun Main(engine: ChatEngine, config: AppConfig, version: String, openRequest: MutableStateFlow<BufferId?>) {
    var tab by rememberSaveable { mutableStateOf(HomeTab.CHANNELS) }
    var chatKey by rememberSaveable { mutableStateOf<String?>(null) }
    var editor by rememberSaveable { mutableStateOf<String?>(null) }
    var profile by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var sheetRequest by remember { mutableStateOf<ChatSheet?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val chat = remember(chatKey) { chatKey?.let { BufferId.parse(it) } }

    val chats by engine.chats.collectAsStateWithLifecycle()
    val networks by engine.networks.collectAsStateWithLifecycle()
    val lists by engine.channelLists.collectAsStateWithLifecycle()
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }
    val gate = rememberSystemGate()

    // Se ha tocado el aviso de un chat.
    val request by openRequest.collectAsStateWithLifecycle()
    LaunchedEffect(request) {
        val id = request ?: return@LaunchedEffect
        chatKey = id.toString()
        editor = null
        profile = false
        picking = false
        // Al volver atrás desde el chat, se cae en la lista donde está (canales o privados).
        tabOf(id, engine.chats.value)?.let { tab = it }
        openRequest.value = null
    }

    LaunchedEffect(engine) {
        engine.events.collect { event ->
            when (event) {
                is EngineEvent.OpenChat -> {
                    chatKey = event.buffer.toString()
                    editor = null
                    profile = false
                    // Un privado abierto desde un canal (o al revés) deja a la vista su lista; si se estaba
                    // explorando canales o en los ajustes, al volver se sigue allí.
                    if (tab == HomeTab.CHANNELS || tab == HomeTab.PRIVATES) tabOf(event.buffer, engine.chats.value)?.let { tab = it }
                }
                is EngineEvent.Renamed -> if (chatKey == event.from.toString()) chatKey = event.to.toString()
                is EngineEvent.ShowWhois -> sheetRequest = ChatSheet.User(event.nick)
                is EngineEvent.Message -> launch { snackbar.showSnackbar(event.text) }
                else -> Unit
            }
        }
    }

    // Cambiar de red, como al elegir otro servidor en mIRC: se sale de las que estén en marcha y se entra en esta.
    // Las otras siguen guardadas en «Redes»; se cae en Canales, que es donde se ve cómo va la conexión.
    val switchTo = remember(engine) {
        { id: String, name: String, fresh: Boolean ->
            val running = engine.networks.value.filter { it.wanted }
            val left = running.filter { it.id != id }
            // Una red recién añadida ([fresh]) ya está conectando por su cuenta: no es que «ya se estuviera» en ella.
            if (!fresh && left.isEmpty() && running.isNotEmpty()) {
                scope.launch { snackbar.showSnackbar(context.getString(R.string.ya_estas_en, name)) }
            } else {
                engine.switchTo(id)
                if (chatKey?.let { BufferId.parse(it)?.network } != id) chatKey = null
                editor = null
                profile = false
                tab = HomeTab.CHANNELS
                val text = when (left.size) {
                    0 -> context.getString(R.string.red_cambiada, name)
                    1 -> context.getString(R.string.red_cambiada_dejando, name, left[0].name)
                    else -> context.getString(R.string.red_cambiada_dejando_varias, name)
                }
                scope.launch { snackbar.showSnackbar(text) }
            }
            Unit
        }
    }

    val gateNow by rememberUpdatedState(gate)
    val actions = remember(engine) {
        object : HomeActions {
            override fun openChat(id: BufferId) {
                chatKey = id.toString()
                profile = false
            }

            override fun newChat(network: String, target: String) {
                engine.openTarget(network, target)
            }

            override fun openConsole(network: String) {
                chatKey = BufferId.status(network).toString()
                profile = false
            }

            override fun connect(network: String) {
                engine.connect(network)
            }

            override fun disconnect(network: String) {
                engine.disconnect(network)
            }

            override fun switchNetwork(network: String) {
                switchTo(network, engine.networks.value.firstOrNull { it.id == network }?.name ?: network, false)
            }

            override fun requestList(network: String) {
                engine.requestList(network)
            }

            override fun updateSettings(change: (Settings) -> Settings) {
                engine.updateSettings(change)
            }

            override fun setNick(nick: String) {
                engine.setNick(nick)
            }

            override fun setAway(away: Boolean) {
                engine.setAway(away)
            }

            override fun addNetwork() {
                picking = true
            }

            override fun editNetwork(id: String) {
                editor = id
            }

            override fun removeNetwork(id: String) {
                engine.removeNetwork(id)
                if (chatKey?.let { BufferId.parse(it)?.network } == id) chatKey = null
            }

            override fun requestOper(network: String) {
                engine.requestOper(network)
            }

            override fun dropOper(network: String) {
                engine.dropOper(network)
            }

            override fun enrollCert(network: String) {
                engine.enrollCert(network)
                // Lo que conteste NickServ sale en los mensajes del servidor: se abren para verlo.
                openConsole(network)
            }

            override fun openProfile() {
                profile = true
            }

            override fun reconnect() {
                engine.reconnect()
            }

            override fun setMuted(id: BufferId, muted: Boolean) {
                engine.setMuted(id, muted)
            }

            override fun closeChat(id: BufferId) {
                engine.closeChat(id)
                if (chatKey == id.toString()) chatKey = null
            }

            override fun allowNotifications() = gateNow.allowNotifications()

            override fun removeBatteryLimit() = gateNow.removeBatteryLimit()
        }
    }

    val state = HomeState(
        chats = chats,
        networks = networks,
        configs = config.networks,
        settings = config.settings,
        lists = lists,
        version = version,
        now = now,
        notificationsBlocked = gate.notificationsBlocked,
        batteryLimited = gate.batteryLimited,
    )
    val holder = rememberSaveableStateHolder()

    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        val twoPane = maxWidth >= TWO_PANE_WIDTH && maxHeight >= TWO_PANE_HEIGHT
        val rail = maxWidth >= RAIL_WIDTH
        val listWidth = (maxWidth * 0.36f).coerceIn(320.dp, 420.dp)

        val chatPane: @Composable (BufferId, (() -> Unit)?) -> Unit = { id, onBack ->
            ChatPane(
                engine = engine,
                id = id,
                settings = config.settings,
                onBack = onBack,
                onGone = { if (chatKey == id.toString()) chatKey = null },
                sheetRequest = sheetRequest,
                onSheetShown = { sheetRequest = null },
            )
        }
        val editorPane: @Composable (String) -> Unit = { id ->
            EditorPane(engine, config, id, onDone = { editor = null }, onCreated = { editor = null; switchTo(it.id, it.name, true) })
        }
        val profilePane: @Composable () -> Unit = { ProfileScreen(state, actions, onBack = { profile = false }) }

        if (twoPane) {
            BackHandler(enabled = editor == null && !profile && tab != HomeTab.CHANNELS) { tab = HomeTab.CHANNELS }
            BackHandler(enabled = editor == null && profile) { profile = false }
            BackHandler(enabled = editor != null) { editor = null }
            Row(Modifier.fillMaxSize()) {
                HomeRail(tab, state, onTab = { tab = it })
                Box(Modifier.width(listWidth).fillMaxHeight()) {
                    holder.SaveableStateProvider(Dest.Home.key) {
                        HomeTabContent(tab, state, actions, onTab = { tab = it }, selected = chat, withRail = true)
                    }
                }
                VerticalDivider()
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    val shown = editor
                    when {
                        shown != null -> holder.SaveableStateProvider(Dest.Editor(shown).key) { editorPane(shown) }
                        profile -> holder.SaveableStateProvider(Dest.Profile.key) { profilePane() }
                        chat != null -> holder.SaveableStateProvider(Dest.Chat(chat).key) { chatPane(chat, null) }
                        else -> EmptyState(
                            title = stringResource(R.string.elige_chat),
                            text = stringResource(R.string.elige_chat_texto),
                            modifier = Modifier.align(Alignment.Center),
                            art = { OndaLogo(72.dp) },
                        )
                    }
                }
            }
        } else {
            val shown = editor
            val dest: Dest = when {
                shown != null -> Dest.Editor(shown)
                profile -> Dest.Profile
                chat != null -> Dest.Chat(chat)
                else -> Dest.Home
            }
            BackHandler(enabled = dest is Dest.Editor) { editor = null }
            BackHandler(enabled = dest is Dest.Profile) { profile = false }
            BackHandler(enabled = dest is Dest.Chat) { chatKey = null }
            BackHandler(enabled = dest is Dest.Home && tab != HomeTab.CHANNELS) { tab = HomeTab.CHANNELS }
            Row(Modifier.fillMaxSize()) {
                if (rail) {
                    HomeRail(
                        tab,
                        state,
                        onTab = {
                            tab = it
                            chatKey = null
                            editor = null
                            profile = false
                        },
                    )
                }
                AnimatedContent(
                    targetState = dest,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    transitionSpec = {
                        // Entrar en un chat avanza hacia la derecha; volver, hacia la izquierda. Corto, para no hacer esperar.
                        val sign = if (targetState.depth >= initialState.depth) 1 else -1
                        (slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { it * sign / 6 } + fadeIn(tween(180)))
                            .togetherWith(slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { -it * sign / 6 } + fadeOut(tween(110)))
                    },
                    label = "pantalla",
                ) { d ->
                    holder.SaveableStateProvider(d.key) {
                        when (d) {
                            Dest.Home -> if (rail) {
                                HomeTabContent(tab, state, actions, onTab = { tab = it }, withRail = true)
                            } else {
                                HomeScreen(state, actions, tab, onTab = { tab = it })
                            }
                            is Dest.Chat -> chatPane(d.id) { chatKey = null }
                            Dest.Profile -> profilePane()
                            is Dest.Editor -> editorPane(d.network)
                        }
                    }
                }
            }
        }

        // Los avisos salen por encima de la barra de pestañas o de la caja de escribir. En el perfil y en los datos
        // de una red no hay nada abajo: ahí bajan del todo, para no tapar lo que se acaba de cambiar.
        val nothingBelow = !twoPane && (editor != null || profile)
        SnackbarHost(
            snackbar,
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(bottom = if (nothingBelow) 4.dp else 84.dp),
        )
    }

    if (picking) {
        NetworkPickerSheet(
            onPick = { net ->
                picking = false
                // Si ya la tenías guardada se vuelve a ella; si no, se guarda y se entra.
                val existing = config.networks.firstOrNull { it.host.equals(net.host, ignoreCase = true) }
                val id = existing?.id ?: Catalog.config(net, config.networks.map { it.id }).also { engine.saveNetwork(it) }.id
                switchTo(id, existing?.name ?: net.name, existing == null)
            },
            onCustom = {
                picking = false
                editor = ""
            },
            onDismiss = { picking = false },
        )
    }
}

/** Una conversación abierta: mientras está a la vista, sus mensajes se dan por leídos. */
@Composable
private fun ChatPane(
    engine: ChatEngine,
    id: BufferId,
    settings: Settings,
    onBack: (() -> Unit)?,
    onGone: () -> Unit,
    sheetRequest: ChatSheet?,
    onSheetShown: () -> Unit,
) {
    val state by engine.buffer(id).collectAsStateWithLifecycle()
    val whois by engine.whois.collectAsStateWithLifecycle()
    val gone by rememberUpdatedState(onGone)
    val actions = remember(engine, id) { EngineChatActions(engine, id) { gone() } }
    val ignored = remember(settings.ignore) { settings.ignore.mapTo(HashSet()) { it.lowercase() } }

    LifecycleStartEffect(engine, id) {
        engine.setActive(id)
        onStopOrDispose { engine.clearActive(id) }
    }

    val current = state
    if (current == null) {
        // El chat puede tardar un instante en existir (recién abierto) o haber desaparecido (cerrado, red borrada).
        LaunchedEffect(id) {
            delay(700)
            if (engine.buffer(id).value == null) gone()
        }
        Box(Modifier.fillMaxSize())
    } else {
        ChatScreen(
            state = current,
            settings = settings,
            actions = actions,
            whois = whois,
            ignored = ignored,
            initialDraft = remember(id) { engine.draft(id) },
            onBack = onBack,
            sheetRequest = sheetRequest,
            onSheetRequestHandled = onSheetShown,
        )
    }
}

@Composable
private fun EditorPane(engine: ChatEngine, config: AppConfig, id: String, onDone: () -> Unit, onCreated: (NetworkConfig) -> Unit) {
    val initial = remember(id) { config.networks.firstOrNull { it.id == id } }
    val certs = remember(engine) {
        CertTools(
            store = engine.certs,
            remove = { engine.removeCert(it) },
            usedBy = { fp -> engine.config.value.networks.filter { it.cert == fp }.map { it.name } },
        )
    }
    NetworkEditorScreen(
        initial = initial,
        takenIds = config.networks.map { it.id },
        certs = certs,
        onSave = {
            engine.saveNetwork(it)
            // Una red escrita a mano es, igual que una de la lista, la red a la que se cambia.
            if (initial == null) onCreated(it) else onDone()
        },
        onBack = onDone,
        onDelete = if (initial == null) {
            null
        } else {
            {
                engine.removeNetwork(id)
                onDone()
            }
        },
    )
}

/** Lo que se hace desde una conversación, traducido a órdenes para el motor. */
private class EngineChatActions(private val engine: ChatEngine, private val id: BufferId, private val onClosed: () -> Unit) : ChatActions {
    override fun send(text: String) {
        engine.send(id, text)
    }

    override fun saveDraft(text: String) = engine.saveDraft(id, text)

    override fun openQuery(nick: String) {
        engine.openQuery(id.network, nick)
    }

    override fun requestWhois(nick: String) {
        engine.requestWhois(id.network, nick)
    }

    override fun setOp(nick: String, on: Boolean) {
        engine.setOp(id, nick, on)
    }

    override fun setVoice(nick: String, on: Boolean) {
        engine.setVoice(id, nick, on)
    }

    override fun kick(nick: String, reason: String) {
        engine.kick(id, nick, reason)
    }

    override fun ban(nick: String, kick: Boolean) {
        engine.ban(id, nick, kick)
    }

    override fun setIgnored(nick: String, on: Boolean) {
        engine.setIgnored(nick, on)
    }

    override fun joinChannel(name: String) {
        engine.openTarget(id.network, name)
    }

    override fun rejoin() {
        engine.rejoin(id)
    }

    override fun leave() {
        engine.closeChat(id)
        onClosed()
    }

    override fun setMuted(on: Boolean) {
        engine.setMuted(id, on)
    }

    override fun reconnect() {
        engine.connect(id.network)
    }
}
