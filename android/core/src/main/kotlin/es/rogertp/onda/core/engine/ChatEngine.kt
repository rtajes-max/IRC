package es.rogertp.onda.core.engine

import es.rogertp.onda.core.cert.CertStore
import es.rogertp.onda.core.cert.Certs
import es.rogertp.onda.core.cert.SecretBox
import es.rogertp.onda.core.cert.Secrets
import es.rogertp.onda.core.irc.Formatting
import es.rogertp.onda.core.irc.Irc
import es.rogertp.onda.core.irc.IrcClient
import es.rogertp.onda.core.irc.IrcMessage
import es.rogertp.onda.core.model.AppConfig
import es.rogertp.onda.core.model.BufferId
import es.rogertp.onda.core.model.BufferKind
import es.rogertp.onda.core.model.BufferState
import es.rogertp.onda.core.model.ChannelListEntry
import es.rogertp.onda.core.model.ChannelListState
import es.rogertp.onda.core.model.ChannelUser
import es.rogertp.onda.core.model.ChatLine
import es.rogertp.onda.core.model.ChatSummary
import es.rogertp.onda.core.model.ConnState
import es.rogertp.onda.core.model.Identity
import es.rogertp.onda.core.model.LineKind
import es.rogertp.onda.core.model.NetworkConfig
import es.rogertp.onda.core.model.NetworkStatus
import es.rogertp.onda.core.model.Nicks
import es.rogertp.onda.core.model.Settings
import es.rogertp.onda.core.model.WhoisInfo
import es.rogertp.onda.core.net.ClientIdentity
import es.rogertp.onda.core.net.SocketTransports
import es.rogertp.onda.core.net.TransportFactory
import es.rogertp.onda.core.text.ModeGroups
import es.rogertp.onda.core.text.Modes
import es.rogertp.onda.core.text.NumericView
import es.rogertp.onda.core.text.Numerics
import es.rogertp.onda.core.text.PrefixInfo
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/** Cosas que el motor avisa a la app una sola vez (no son estado). */
sealed interface EngineEvent {
    /** Mención o privado que merece un aviso. */
    data class Notify(
        val buffer: BufferId,
        val title: String,
        val networkName: String,
        val nick: String,
        val text: String,
        val isPrivate: Boolean,
        val time: Long,
    ) : EngineEvent

    /** Se ha leído un chat: sus avisos ya sobran. */
    data class Read(val buffer: BufferId) : EngineEvent

    /** Conviene abrir este chat (p. ej. tras /join o /query). */
    data class OpenChat(val buffer: BufferId) : EngineEvent

    /** Enseñar la ficha de una persona (p. ej. tras /whois). */
    data class ShowWhois(val network: String, val nick: String) : EngineEvent

    /** Un chat privado ha cambiado de nombre porque la persona ha cambiado de apodo. */
    data class Renamed(val from: BufferId, val to: BufferId) : EngineEvent

    /** Aviso breve para enseñar un momento en pantalla. */
    data class Message(val text: String) : EngineEvent
}

/** Lo que se recuerda entre sesiones además de la configuración. */
@Serializable
internal data class SavedState(
    /** Privados abiertos de cada red. */
    val queries: Map<String, List<String>> = emptyMap(),
    /** Hora de la última línea leída de cada chat. */
    val lastRead: Map<String, Long> = emptyMap(),
    /** Redes que el usuario ha desconectado a mano: no conectan solas hasta que lo pida. */
    val off: List<String> = emptyList(),
    /** Redes apartadas (se dejaron al pasar a otra): siguen guardadas, pero sus chats no salen en las listas. */
    val aside: List<String> = emptyList(),
)

@Serializable
internal data class StoredLine(
    val t: Long,
    val k: String,
    val x: String,
    val n: String = "",
    val p: String = "",
    val s: Boolean = false,
    val h: Boolean = false,
    val m: String = "",
)

/**
 * El motor de Onda: mantiene las conexiones, los chats y sus líneas, y publica todo como estado inmutable
 * para la interfaz. Todo su estado se toca desde un único hilo; los métodos públicos se pueden llamar desde
 * cualquiera.
 */
class ChatEngine(
    private val storage: Storage,
    private val transports: TransportFactory = SocketTransports,
    actor: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: TimeZone = TimeZone.getDefault(),
    private val retryDelays: LongArray = RETRY_DELAYS,
    private val tick: Long = TICK,
    /** Con qué cifrar en disco las contraseñas y las claves de los certificados. Sin él se guardan tal cual. */
    private val secrets: SecretBox? = null,
    /** Espera tras entrar en una red antes de pedir el estado de operador (por si el servidor lo da él solo al ver el certificado). */
    private val operDelay: Long = OPER_DELAY,
    /** Cuánto se espera la respuesta a un OPER antes de dar por hecho que no va a llegar. */
    private val operSilence: Long = OPER_SILENCE,
) {
    private class User(var nick: String, var prefix: String = "", var away: Boolean = false, var host: String = "")

    private class Buf(val net: Net, var id: BufferId, var title: String, val kind: BufferKind, val created: Long) {
        val lines = ArrayList<ChatLine>()
        val users = HashMap<String, User>()
        var names: HashMap<String, User>? = null
        var topic = ""
        var joined = kind != BufferKind.CHANNEL
        var joining = false
        val modes = HashMap<Char, String>()
        var unread = 0
        var mentions = 0
        var readMarker = Long.MAX_VALUE
        var lastRead = 0L
        val talkers = HashMap<String, Long>()
        val msgids = HashSet<String>()
        val pending = ArrayList<Long>()
        var preview: ChatLine? = null
        var lastTime = 0L
        var usersDirty = true
        var usersSnapshot: List<ChannelUser> = emptyList()
        var lastAway = ""
        lateinit var flow: MutableStateFlow<BufferState?>
    }

    /** Un lote de líneas que el servidor manda juntas; el de historial dice además de qué chat es. */
    private class Batch(val type: String, val target: String) {
        val history: Boolean get() = type.contains("chathistory")
    }

    private class Net(var config: NetworkConfig) {
        val id: String get() = config.id
        var client: IrcClient? = null
        var state = ConnState.DISCONNECTED
        var wanted = false

        /** Desconectada a mano: no vuelve a conectar sola (tampoco al abrir la app) hasta que el usuario lo pida. */
        var off = false

        /** Apartada: se dejó al pasar a otra red. Sigue guardada, pero sus chats no salen en las listas hasta volver a ella. */
        var aside = false

        /**
         * La conexión anterior, que todavía se está despidiendo. Hasta que termine no se abre otra: el servidor seguiría
         * viendo el apodo ocupado y habría que entrar con el de repuesto.
         */
        var leaving: IrcClient? = null
        var attempts = 0
        var retryJob: Job? = null
        var retryAt = 0L
        var error = ""
        var nick = ""
        var away = false
        val buffers = LinkedHashMap<String, Buf>()
        var prefix = PrefixInfo()
        var groups = ModeGroups()
        val batches = HashMap<String, Batch>()
        val ctcpTimes = ArrayDeque<Long>()
        var list: ArrayList<ChannelListEntry>? = null
        var listJob: Job? = null

        /** La lista ya se ha vuelto a pedir una vez porque el servidor hacía esperar: no se insiste más. */
        var listRetried = false

        /** Cuándo se terminó de entrar en la red: hay servidores que no dejan hacer algunas cosas a quien acaba de llegar. */
        var readyAt = 0L
        var whoisJob: Job? = null

        /** Apodo que se quiere y no se tiene (estaba ocupado): se coge en cuanto queda libre. Vacío si no hay ninguno pendiente. */
        var regain = ""
        var regainTries = 0
        var regainTicks = 0

        /** Preguntas e intentos hechos por cuenta del motor cuya respuesta no hay que enseñar. */
        var regainAsked = 0
        var regainPending = 0

        /** Modos de usuario propios en esta conexión (la «o» es la de operador de red). */
        var umodes = ""
        val oper: Boolean get() = 'o' in umodes

        /** El último OPER enviado, para entender la respuesta. */
        var operAsked: OperAsk? = null

        /** Los datos de operador guardados que el servidor ya ha rechazado: con ellos no se vuelve a pedir al conectar. */
        var operRejected: String? = null

        /** Los datos de operador guardados que el servidor ya ha aceptado en esta conexión: si luego dice que no, no es por ellos. */
        var operGranted: String? = null

        /** Cuándo se ha pedido dejar el estado de operador (0: no se ha pedido), para confirmarlo cuando el servidor lo quite. */
        var operDropAt = 0L

        /** Se ha iniciado sesión con la contraseña porque la red aún no conoce el certificado. */
        var certUnknown = false
    }

    /** Un OPER enviado: cuándo, si fue automático y con qué datos guardados (vacío si se escribieron a mano; véase [operKey]). */
    private class OperAsk(val at: Long, val auto: Boolean, val key: String) {
        /** Lo que ha ido diciendo el servidor desde que se pidió, por si no contesta de otra forma. */
        val said = ArrayList<String>()
    }

    /** Un fallo interno que no debe tumbar el motor; la app lo puede registrar. */
    @Volatile
    var onError: (Throwable) -> Unit = {}

    private val scope = CoroutineScope(SupervisorJob() + actor + CoroutineExceptionHandler { _, e -> onError(e) })
    private val disk = io.limitedParallelism(1)
    private val json = Json { ignoreUnknownKeys = true }

    private val _config = MutableStateFlow(AppConfig())
    private val _loaded = MutableStateFlow(false)
    private val _networks = MutableStateFlow<List<NetworkStatus>>(emptyList())
    private val _chats = MutableStateFlow<List<ChatSummary>>(emptyList())
    private val _whois = MutableStateFlow<WhoisInfo?>(null)
    private val _lists = MutableStateFlow<Map<String, ChannelListState>>(emptyMap())
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val flows = ConcurrentHashMap<BufferId, MutableStateFlow<BufferState?>>()

    val config: StateFlow<AppConfig> get() = _config

    /** La configuración guardada ya se ha leído (antes de eso no se sabe si hay que enseñar la bienvenida). */
    val loaded: StateFlow<Boolean> get() = _loaded
    val networks: StateFlow<List<NetworkStatus>> get() = _networks
    val chats: StateFlow<List<ChatSummary>> get() = _chats
    val whois: StateFlow<WhoisInfo?> get() = _whois
    val channelLists: StateFlow<Map<String, ChannelListState>> get() = _lists
    val events: SharedFlow<EngineEvent> get() = _events

    /**
     * Los certificados de cliente guardados: crear, importar, exportar. Sus métodos leen y escriben en disco, así
     * que se llaman fuera del hilo de la interfaz. Para borrar uno, [removeCert], que además lo quita de las redes.
     */
    val certs = CertStore(storage, secrets, clock)

    /** El contenido de un chat; vale null si el chat no existe (o se ha cerrado). */
    fun buffer(id: BufferId): StateFlow<BufferState?> = flows.getOrPut(id) { MutableStateFlow(null) }

    private val nets = LinkedHashMap<String, Net>()
    private var saved = SavedState()
    private var nextId = 1L
    private var activeId: BufferId? = null
    private var online = true
    private var started = false
    private val dirty = LinkedHashSet<Buf>()
    private var chatsDirty = false
    private var netsDirty = false
    private var stateDirty = false
    private var stateJob: Job? = null
    private val pendingLines = HashMap<BufferId, ArrayList<String>>()
    private var linesJob: Job? = null
    private val settings: Settings get() = _config.value.settings

    // ───────────────────────── API pública ─────────────────────────

    /** Lee lo guardado y conecta las redes que lo tengan pedido. */
    fun start() = post {
        if (started) return@post
        started = true
        val cfg = storage.read(CONFIG)?.let { runCatching { json.decodeFromString<AppConfig>(it) }.getOrNull() }?.let { unsealed(it) } ?: AppConfig()
        saved = storage.read(STATE)?.let { runCatching { json.decodeFromString<SavedState>(it) }.getOrNull() } ?: SavedState()
        _config.value = cfg
        for (n in cfg.networks) addNet(n)
        showSomething()
        flush()
        _loaded.value = true
        if (cfg.onboarded) for (net in nets.values) if (net.config.autoconnect && !net.off) connectNet(net)
        onDisk { certs.load() }
        scope.launch {
            while (true) {
                delay(tick)
                for (net in nets.values) {
                    net.client?.tick()
                    regainTick(net)
                }
            }
        }
    }

    /** Termina la bienvenida: guarda el apodo y la primera red, y conecta. */
    fun completeOnboarding(nick: String, network: NetworkConfig) = post {
        val cfg = _config.value
        val net = network.copy(id = network.id.ifEmpty { "red" })
        setConfig(cfg.copy(settings = cfg.settings.copy(nick = Nicks.clean(nick)), networks = cfg.networks.filter { it.id != net.id } + net, onboarded = true))
        val existing = nets[net.id]
        if (existing == null) addNet(net) else existing.config = net
        nets[net.id]?.let { connectNet(it) }
    }

    fun updateSettings(change: (Settings) -> Settings) = post {
        val cfg = _config.value
        val next = change(cfg.settings)
        if (next == cfg.settings) return@post
        setConfig(cfg.copy(settings = next))
        if (next.muted != cfg.settings.muted || next.ignore != cfg.settings.ignore) {
            for (net in nets.values) for (b in net.buffers.values) touch(b)
            chatsDirty = true
        }
    }

    /** Cambia el apodo general (y lo pide en las redes conectadas que no tengan uno propio). */
    fun setNick(nick: String) = post {
        val clean = Nicks.clean(nick)
        if (clean.isEmpty()) return@post
        val cfg = _config.value
        setConfig(cfg.copy(settings = cfg.settings.copy(nick = clean)))
        for (net in nets.values) {
            if (net.config.nick.isNotEmpty()) continue
            val c = net.client
            if (c == null) {
                net.nick = clean
            } else if (c.registered) {
                // Si ahora mismo está ocupado, el servidor lo dice; y se coge en cuanto quede libre.
                wantNick(net, if (net.nick == clean) "" else clean)
                if (net.nick != clean) c.send(Irc.format("NICK", listOf(clean)))
            }
            // Si aún se está conectando, se pide nada más entrar (ver onRegistered).
        }
        netsDirty = true
    }

    /** Corta y vuelve a conectar las redes que están en marcha: así se estrenan el ident y el nombre real nuevos. */
    fun reconnect() = post {
        for (net in nets.values) if (net.client != null) restart(net)
        netsDirty = true
        chatsDirty = true
    }

    /** Añade una red o cambia sus datos. Si cambian los datos de conexión de una red conectada, reconecta. */
    fun saveNetwork(network: NetworkConfig) = post {
        val cfg = _config.value
        val old = cfg.networks.firstOrNull { it.id == network.id }
        val fixed = if (old != null) network.copy(autojoin = old.autojoin) else network
        // Quien guarda la red ha visto sus contraseñas tal como están: las que no se pudieron leer ya no se conservan.
        forgetLost(fixed.id)
        setConfig(cfg.copy(networks = if (old == null) cfg.networks + fixed else cfg.networks.map { if (it.id == fixed.id) fixed else it }))
        val net = nets[fixed.id]
        if (net == null) {
            val created = addNet(fixed)
            if (fixed.autoconnect) turnOn(created)
        } else {
            val reconnect = old == null || old.host != fixed.host || old.port != fixed.port || old.tls != fixed.tls || old.password != fixed.password ||
                old.saslAccount != fixed.saslAccount || old.saslPassword != fixed.saslPassword || old.allowInvalidCert != fixed.allowInvalidCert || old.nick != fixed.nick ||
                old.cert != fixed.cert || old.saslExternal != fixed.saslExternal
            net.config = fixed
            for (b in net.buffers.values) touch(b)
            if (reconnect && (net.wanted || net.client != null)) restart(net)
            // Con datos de operador nuevos no hace falta reconectar: se pide el estado con ellos ahora.
            else if (old != null && (operKey(old) != operKey(fixed) || !old.operAuto)) net.client?.takeIf { it.ready }?.let { autoOper(net, it) }
        }
        netsDirty = true
        chatsDirty = true
    }

    fun removeNetwork(id: String) = post {
        val net = nets.remove(id) ?: return@post
        net.wanted = false
        net.retryJob?.cancel()
        net.client?.let { c ->
            net.client = null
            c.quit(settings.quitMessage)
        }
        for (b in net.buffers.values) {
            b.flow.value = null
            dirty.remove(b)
            pendingLines.remove(b.id)
        }
        if (activeId?.network == id) activeId = null
        forgetLost(id)
        val cfg = _config.value
        setConfig(cfg.copy(networks = cfg.networks.filter { it.id != id }))
        saved = saved.copy(queries = saved.queries - id, lastRead = saved.lastRead.filterKeys { BufferId.parse(it)?.network != id })
        showSomething()
        stateChanged()
        _lists.value = _lists.value - id
        onDisk { storage.deleteNetwork(id) }
        netsDirty = true
        chatsDirty = true
    }

    /** Conecta una red, sin soltar las que ya estén en marcha. */
    fun connect(network: String) = post { nets[network]?.let { turnOn(it) } }

    /** Desconecta una red. Se queda así, también al volver a abrir la app, hasta que se pida conectarla. */
    fun disconnect(network: String) = post { nets[network]?.let { turnOff(it, settings.quitMessage) } }

    /** Borra un certificado guardado y lo quita de las redes que lo tenían (las conexiones abiertas siguen como están). */
    fun removeCert(fp: String) = post {
        certs.remove(fp)
        val cfg = _config.value
        if (cfg.networks.none { it.cert == fp }) return@post
        setConfig(cfg.copy(networks = cfg.networks.map { if (it.cert == fp) it.copy(cert = "", saslExternal = false) else it }))
        for (net in nets.values) if (net.config.cert == fp) net.config = net.config.copy(cert = "", saslExternal = false)
        netsDirty = true
    }

    /** Pide el estado de operador con los datos guardados en la red (lo mismo que escribir /oper). */
    fun requestOper(network: String) = post { nets[network]?.let { askOper(here(it), emptyList(), "") } }

    /** Renuncia al estado de operador en esta conexión (hasta volver a pedirlo o reconectar). */
    fun dropOper(network: String) = post {
        val net = nets[network] ?: return@post
        val c = net.client?.takeIf { it.registered } ?: return@post
        if (!net.oper) return@post
        net.operDropAt = clock()
        c.send("MODE ${net.nick} -o")
    }

    /**
     * Da de alta el certificado de la red en la cuenta con la que se ha iniciado sesión, para entrar con él las
     * próximas veces. Es lo que piden Ergo, Anope y Atheme: decírselo a NickServ.
     */
    fun enrollCert(network: String) = post {
        val net = nets[network] ?: return@post
        val c = net.client?.takeIf { it.registered } ?: return@post
        val fp = net.config.cert
        if (fp.isEmpty()) return@post
        c.send(Irc.format("PRIVMSG", listOf("NickServ", "CERT ADD $fp")))
        net.certUnknown = false
        netsDirty = true
        console(net, "Se ha pedido a NickServ que apunte tu certificado en tu cuenta: mira lo que contesta. Si lo acepta, la próxima vez entrarás con él.")
    }

    /** Desconecta todo lo que esté en marcha (el botón del aviso permanente). Al volver, se ve todo como estaba. */
    fun disconnectAll() = post {
        val running = nets.values.filter { it.wanted || it.client != null }
        if (running.isEmpty()) return@post
        for (net in running) {
            net.off = true
            net.aside = false
            stop(net, settings.quitMessage)
        }
        powerChanged()
    }

    /**
     * Cambia de red, como al elegir otro servidor en mIRC: sale de las que estén en marcha y entra en esta.
     * Las demás siguen guardadas (con sus canales y su historial), pero apartadas hasta que se vuelva a ellas.
     */
    fun switchTo(network: String) = post {
        val net = nets[network] ?: return@post
        for (other in nets.values) {
            if (other === net) continue
            if (other.wanted || other.client != null) stop(other, settings.quitMessage)
            setAside(other)
        }
        turnOn(net)
    }

    /** El móvil ha ganado o perdido la conexión a internet (o ha cambiado de red). */
    fun networkChanged(available: Boolean) = post {
        online = available
        for (net in nets.values) {
            val c = net.client
            if (available) {
                if (c == null) {
                    if (net.wanted) connectNet(net)
                } else {
                    c.nudge(NUDGE_GRACE)
                }
            } else if (c != null) {
                // Sin red la conexión no puede seguir viva: se comprueba ya, en vez de esperar minutos a notarlo.
                c.nudge(LOST_GRACE)
            } else if (net.wanted) {
                net.retryJob?.cancel()
                net.retryJob = null
                net.retryAt = 0
                net.error = WAITING_NETWORK
                netsDirty = true
            }
        }
    }

    /** La app vuelve a estar a la vista: si alguna red se quedó desconectada, se intenta ya. */
    fun resume() = post {
        for (net in nets.values) {
            val c = net.client
            if (c == null) {
                if (net.wanted && online) connectNet(net)
            } else if (c.silence() > 30_000) {
                c.nudge(NUDGE_GRACE)
            }
        }
    }

    /** Escribe ya en disco lo pendiente (la app pasa a segundo plano). */
    fun persistNow() = post {
        flushLines()
        if (stateDirty) saveState()
    }

    /** El chat que el usuario tiene delante: sus mensajes se dan por leídos. */
    fun setActive(id: BufferId) = post {
        val previous = activeId
        if (previous != null && previous != id) leave(previous)
        activeId = id
        val b = find(id) ?: return@post
        if (b.unread == 0 && b.mentions == 0) b.readMarker = Long.MAX_VALUE
        b.unread = 0
        b.mentions = 0
        markRead(b)
        touch(b)
        chatsDirty = true
        _events.tryEmit(EngineEvent.Read(id))
    }

    /** El usuario deja de ver ese chat (si es el que estaba activo). */
    fun clearActive(id: BufferId) = post {
        if (activeId == id) {
            leave(id)
            activeId = null
        }
    }

    /** Da por leído un chat sin abrirlo (por ejemplo, desde su notificación). */
    fun markRead(id: BufferId) = post {
        val b = find(id) ?: return@post
        b.unread = 0
        b.mentions = 0
        b.readMarker = b.lines.lastOrNull()?.id ?: (nextId - 1)
        markRead(b)
        touch(b)
        chatsDirty = true
        _events.tryEmit(EngineEvent.Read(id))
    }

    /** Lo que se estaba escribiendo en un chat sin llegar a enviarlo (se conserva mientras la app siga abierta). */
    fun saveDraft(id: BufferId, text: String) {
        if (text.isEmpty()) drafts.remove(id) else drafts[id] = text
    }

    fun draft(id: BufferId): String = drafts[id] ?: ""

    private val drafts = ConcurrentHashMap<BufferId, String>()

    /** Lo que el usuario escribe en un chat: texto o una orden con «/». */
    fun send(id: BufferId, text: String) = post {
        val b = find(id) ?: return@post
        for (line in text.split('\n')) {
            val l = line.trimEnd('\r')
            if (l.isBlank()) continue
            if (l.startsWith("/") && !l.startsWith("//")) command(b, l.substring(1)) else say(b, if (l.startsWith("//")) l.substring(1) else l)
        }
    }

    /** Entrar en un canal (y dejarlo guardado para las próximas veces). */
    fun join(network: String, channel: String, key: String = "") = post { nets[network]?.let { joinChannel(it, channel, key, open = false) } }

    /** Abrir un chat a partir de lo que se escribe en «Nuevo chat»: canal (#…) o apodo. */
    fun openTarget(network: String, target: String) = post {
        val net = nets[network] ?: return@post
        val name = target.trim()
        if (name.isEmpty()) return@post
        if (isChannelName(net, name)) joinChannel(net, name, "", open = true)
        else {
            val b = query(net, Nicks.clean(name).ifEmpty { return@post })
            _events.tryEmit(EngineEvent.OpenChat(b.id))
        }
    }

    fun openQuery(network: String, nick: String) = post {
        val net = nets[network] ?: return@post
        val b = query(net, nick)
        _events.tryEmit(EngineEvent.OpenChat(b.id))
    }

    /** Volver a entrar en un canal del que se salió (expulsión, error al entrar…). */
    fun rejoin(id: BufferId) = post {
        val b = find(id) ?: return@post
        if (b.kind == BufferKind.CHANNEL) joinChannel(b.net, b.title, "", open = false)
    }

    /** Salir de un canal o cerrar un privado: el chat desaparece de la lista. */
    fun closeChat(id: BufferId, reason: String = "") = post {
        val b = find(id) ?: return@post
        if (b.kind == BufferKind.STATUS) return@post
        closeBuf(b, reason)
    }

    fun setMuted(id: BufferId, muted: Boolean) = updateSettings { s ->
        val key = id.toString()
        if (muted) (if (key in s.muted) s else s.copy(muted = s.muted + key)) else s.copy(muted = s.muted - key)
    }

    fun setIgnored(nick: String, ignored: Boolean) = updateSettings { s ->
        val has = s.ignore.any { Nicks.same(it, nick) }
        when {
            ignored && !has -> s.copy(ignore = s.ignore + nick)
            !ignored && has -> s.copy(ignore = s.ignore.filter { !Nicks.same(it, nick) })
            else -> s
        }
    }

    fun setAway(away: Boolean) = post {
        for (net in nets.values) {
            val c = net.client ?: continue
            if (!c.registered) continue
            c.send(if (away) Irc.format("AWAY", listOf(settings.awayMessage.ifBlank { "Ausente" })) else "AWAY")
        }
    }

    /** Pide la información de una persona; el resultado llega por [whois]. */
    fun requestWhois(network: String, nick: String) = post { nets[network]?.let { askWhois(it, nick) } }

    fun clearWhois() = post { _whois.value = null }

    /** Pide la lista de canales de una red; el resultado llega por [channelLists]. */
    fun requestList(network: String) = post { nets[network]?.let { askList(it) } }

    fun setOp(id: BufferId, nick: String, on: Boolean) = post { find(id)?.let { mode(it, if (on) "+o" else "-o", listOf(nick)) } }

    fun setVoice(id: BufferId, nick: String, on: Boolean) = post { find(id)?.let { mode(it, if (on) "+v" else "-v", listOf(nick)) } }

    fun kick(id: BufferId, nick: String, reason: String) = post {
        val b = find(id) ?: return@post
        b.net.client?.send(Irc.format("KICK", if (reason.isBlank()) listOf(b.title, nick) else listOf(b.title, nick, reason)))
    }

    fun ban(id: BufferId, nick: String, alsoKick: Boolean, reason: String = "") = post {
        val b = find(id) ?: return@post
        val mask = if (Modes.isMask(nick)) nick else Modes.banMask(nick, b.users[Irc.lower(nick)]?.host?.ifEmpty { null })
        mode(b, "+b", listOf(mask))
        if (alsoKick && !Modes.isMask(nick)) b.net.client?.send(Irc.format("KICK", if (reason.isBlank()) listOf(b.title, nick) else listOf(b.title, nick, reason)))
    }

    /** Cierra todo (para pruebas o al salir del todo). */
    fun shutdown() {
        post {
            flushLines()
            if (stateDirty) saveState()
            for (net in nets.values) {
                net.wanted = false
                net.retryJob?.cancel()
                net.client?.close()
            }
        }
        scope.launch {
            delay(200)
            scope.cancel()
        }
    }

    // ───────────────────────── Interior: estado y publicación ─────────────────────────

    private fun post(block: () -> Unit): Job = scope.launch {
        try {
            block()
        } catch (e: Exception) {
            onError(e)
        }
        flush()
    }

    private fun onDisk(block: () -> Unit) {
        scope.launch(disk) { runCatching(block) }
    }

    private fun setConfig(cfg: AppConfig) {
        _config.value = cfg
        val text = json.encodeToString(AppConfig.serializer(), sealed(cfg))
        onDisk { storage.write(CONFIG, text) }
    }

    // Las contraseñas de las redes van cifradas en disco cuando hay con qué ([secrets]); en memoria, tal cual.

    /** Lo ya cifrado (texto → cifrado): así no se cifra otra vez lo mismo en cada guardado, ni cambia el archivo. */
    private val sealedCache = HashMap<String, String>()

    /**
     * Contraseñas guardadas que no se han podido abrir («red campo» → lo que hay en disco). En memoria quedan
     * vacías, pero al guardar se conserva lo que había: si el fallo es pasajero, no se pierden.
     */
    private val lost = HashMap<String, String>()

    private fun forgetLost(network: String) {
        lost.keys.removeAll { it.startsWith("$network ") }
    }

    private fun unsealed(cfg: AppConfig): AppConfig {
        fun open(net: String, field: String, stored: String): String {
            if (!stored.startsWith(Secrets.PREFIX)) return stored
            val plain = Secrets.open(secrets, stored)
            if (plain == null) {
                lost["$net $field"] = stored
                return ""
            }
            sealedCache[plain] = stored
            return plain
        }
        return cfg.copy(networks = cfg.networks.map {
            it.copy(password = open(it.id, "password", it.password), saslPassword = open(it.id, "saslPassword", it.saslPassword), operPassword = open(it.id, "operPassword", it.operPassword))
        })
    }

    private fun sealed(cfg: AppConfig): AppConfig {
        if (secrets == null && lost.isEmpty()) return cfg

        fun seal(net: String, field: String, plain: String): String {
            if (plain.isEmpty()) return lost["$net $field"] ?: ""
            sealedCache[plain]?.let { return it }
            val stored = Secrets.seal(secrets, plain)
            if (stored != plain) sealedCache[plain] = stored
            return stored
        }
        return cfg.copy(networks = cfg.networks.map {
            it.copy(password = seal(it.id, "password", it.password), saslPassword = seal(it.id, "saslPassword", it.saslPassword), operPassword = seal(it.id, "operPassword", it.operPassword))
        })
    }

    private fun stateChanged() {
        stateDirty = true
        if (stateJob == null) {
            stateJob = scope.launch {
                delay(STATE_DELAY)
                stateJob = null
                if (stateDirty) saveState()
            }
        }
    }

    private fun saveState() {
        stateDirty = false
        val queries = HashMap<String, List<String>>()
        val lastRead = HashMap<String, Long>()
        for (net in nets.values) {
            val q = net.buffers.values.filter { it.kind == BufferKind.QUERY }.map { it.title }
            if (q.isNotEmpty()) queries[net.id] = q
            for (b in net.buffers.values) if (b.lastRead > 0 && b.kind != BufferKind.STATUS) lastRead[b.id.toString()] = b.lastRead
        }
        saved = SavedState(queries, lastRead, off = nets.values.filter { it.off }.map { it.id }, aside = nets.values.filter { it.aside }.map { it.id })
        val text = json.encodeToString(SavedState.serializer(), saved)
        onDisk { storage.write(STATE, text) }
    }

    private fun persist(b: Buf, line: ChatLine) {
        if (b.kind == BufferKind.STATUS || line.noise || !(line.kind.isMessage || line.kind == LineKind.KICK || line.kind == LineKind.TOPIC)) return
        val stored = StoredLine(line.time, line.kind.name, line.text, line.nick, line.prefix, line.self, line.highlight, line.msgid)
        pendingLines.getOrPut(b.id) { ArrayList() }.add(json.encodeToString(StoredLine.serializer(), stored))
        if (linesJob == null) {
            linesJob = scope.launch {
                delay(LINES_DELAY)
                linesJob = null
                flushLines()
            }
        }
    }

    private fun flushLines() {
        if (pendingLines.isEmpty()) return
        val batch = HashMap(pendingLines)
        pendingLines.clear()
        onDisk { for ((id, lines) in batch) storage.appendLines(id, lines) }
    }

    private fun touch(b: Buf) {
        dirty.add(b)
    }

    private fun flush() {
        if (dirty.isNotEmpty()) {
            for (b in dirty) if (b.net.buffers[b.id.key] === b && nets[b.net.id] === b.net) publish(b)
            dirty.clear()
        }
        if (chatsDirty) {
            chatsDirty = false
            _chats.value = nets.values.filter { !it.aside }.flatMap { net -> net.buffers.values.filter { it.kind != BufferKind.STATUS }.map { summary(it) } }
                .sortedByDescending { maxOf(it.lastTime, sortTimes[it.id] ?: 0L) }
        }
        if (netsDirty) {
            netsDirty = false
            _networks.value = nets.values.map { net ->
                NetworkStatus(
                    id = net.id,
                    name = net.config.name,
                    state = net.state,
                    nick = net.nick.ifEmpty { net.config.nick.ifEmpty { settings.nick } },
                    lagMs = net.client?.lagMs ?: -1,
                    away = net.away,
                    retryAt = net.retryAt,
                    error = net.error,
                    hasHistory = net.client?.let { it.has("draft/chathistory") || it.has("chathistory") } ?: false,
                    wanted = net.wanted,
                    aside = net.aside,
                    pendingNick = net.regain,
                    oper = net.oper,
                    canOper = net.config.operName.isNotEmpty(),
                    certUnknown = net.certUnknown,
                )
            }
        }
    }

    private val sortTimes = HashMap<BufferId, Long>()

    private fun muted(b: Buf): Boolean = b.id.toString() in settings.muted

    private fun connected(net: Net): Boolean = net.state == ConnState.CONNECTED

    private fun summary(b: Buf): ChatSummary {
        val p = b.preview
        return ChatSummary(
            id = b.id,
            title = b.title,
            kind = b.kind,
            networkName = b.net.config.name,
            unread = b.unread,
            mentions = b.mentions,
            lastText = p?.text ?: "",
            lastNick = p?.nick ?: "",
            lastKind = p?.kind,
            lastSelf = p?.self ?: false,
            lastTime = b.lastTime,
            joined = b.kind != BufferKind.CHANNEL || b.joined || b.joining || !connected(b.net),
            muted = muted(b),
            users = b.users.size,
        )
    }

    private fun publish(b: Buf) {
        if (b.usersDirty) {
            b.usersDirty = false
            val order = b.net.prefix.chars
            b.usersSnapshot = b.users.values
                .sortedWith(compareBy<User>({ rank(order, it.prefix) }, { it.nick.lowercase() }))
                .map { ChannelUser(it.nick, it.prefix, it.away) }
        }
        b.flow.value = BufferState(
            id = b.id,
            title = b.title,
            kind = b.kind,
            networkName = b.net.config.name,
            lines = ArrayList(b.lines),
            users = b.usersSnapshot,
            topic = b.topic,
            joined = b.kind != BufferKind.CHANNEL || b.joined || b.joining,
            myPrefix = b.users[Irc.lower(b.net.nick)]?.prefix ?: "",
            myNick = b.net.nick,
            modes = HashMap(b.modes),
            readMarker = b.readMarker,
            connected = connected(b.net),
            muted = muted(b),
        )
    }

    private fun rank(order: String, prefix: String): Int {
        if (prefix.isEmpty()) return order.length
        val i = order.indexOf(prefix[0])
        return if (i < 0) order.length else i
    }

    private fun find(id: BufferId): Buf? = nets[id.network]?.buffers?.get(id.key)

    private fun leave(id: BufferId) {
        val b = find(id) ?: return
        b.readMarker = b.lines.lastOrNull()?.id ?: (nextId - 1)
        markRead(b)
        touch(b)
    }

    private fun markRead(b: Buf) {
        val last = b.lines.lastOrNull()?.time ?: return
        if (last > b.lastRead) {
            b.lastRead = last
            stateChanged()
        }
    }

    private fun addNet(config: NetworkConfig): Net {
        val net = Net(config)
        nets[config.id] = net
        net.aside = config.id in saved.aside
        net.off = net.aside || config.id in saved.off
        net.nick = config.nick.ifEmpty { settings.nick }
        buf(net, config.name, BufferKind.STATUS)
        for (entry in config.autojoin) buf(net, entry.substringBefore(' '), BufferKind.CHANNEL)
        for (q in saved.queries[config.id] ?: emptyList()) buf(net, q, BufferKind.QUERY)
        netsDirty = true
        chatsDirty = true
        return net
    }

    private fun buf(net: Net, name: String, kind: BufferKind): Buf {
        val key = if (kind == BufferKind.STATUS) BufferId.STATUS else Irc.lower(name)
        net.buffers[key]?.let { return it }
        val b = Buf(net, BufferId(net.id, key), name, kind, clock())
        b.flow = flows.getOrPut(b.id) { MutableStateFlow(null) }
        if (kind != BufferKind.STATUS) {
            load(b)
            if (b.lastRead == 0L) {
                // Chat nuevo: lo que llegue a partir de ahora cuenta como no leído hasta que se abra;
                // el historial anterior que mande el servidor es solo contexto.
                b.lastRead = b.lines.lastOrNull()?.time ?: (clock() - 1)
                stateChanged()
            }
        }
        net.buffers[key] = b
        sortTimes[b.id] = if (b.lastTime > 0) 0L else b.created
        touch(b)
        chatsDirty = true
        return b
    }

    private fun load(b: Buf) {
        val lastRead = saved.lastRead[b.id.toString()] ?: 0L
        b.lastRead = lastRead
        var marker = nextId - 1
        for (raw in storage.readLines(b.id, LOAD_LINES)) {
            val s = runCatching { json.decodeFromString(StoredLine.serializer(), raw) }.getOrNull() ?: continue
            val kind = runCatching { LineKind.valueOf(s.k) }.getOrDefault(LineKind.INFO)
            val line = ChatLine(id = nextId++, time = s.t, kind = kind, text = s.x, nick = s.n, prefix = s.p, self = s.s, highlight = s.h, msgid = s.m)
            b.lines.add(line)
            if (s.m.isNotEmpty()) b.msgids.add(s.m)
            if (kind.isMessage || kind == LineKind.KICK) b.preview = line
            if (kind.isMessage) b.lastTime = maxOf(b.lastTime, s.t)
            if (lastRead == 0L || s.t <= lastRead) marker = line.id
            else if (kind.isMessage && !s.s) {
                b.unread++
                if (s.h && b.kind == BufferKind.CHANNEL) b.mentions++
            }
        }
        b.readMarker = if (b.unread > 0) marker else (nextId - 1)
    }

    private fun query(net: Net, nick: String): Buf {
        val existing = net.buffers[Irc.lower(nick)]
        if (existing != null) return existing
        val b = buf(net, nick, BufferKind.QUERY)
        stateChanged()
        return b
    }

    private fun closeBuf(b: Buf, reason: String = "") {
        val net = b.net
        if (b.kind == BufferKind.CHANNEL) {
            if (b.joined || b.joining) net.client?.send(Irc.format("PART", if (reason.isBlank()) listOf(b.title) else listOf(b.title, reason)))
            setAutojoin(net, b.title, null)
        }
        net.buffers.remove(b.id.key)
        dirty.remove(b)
        b.flow.value = null
        pendingLines.remove(b.id)
        drafts.remove(b.id)
        sortTimes.remove(b.id)
        if (activeId == b.id) activeId = null
        onDisk { storage.deleteLines(b.id) }
        stateChanged()
        chatsDirty = true
        _events.tryEmit(EngineEvent.Read(b.id))
    }

    /** Guarda (o quita, con [entry] nulo) un canal de la lista de canales en los que se entra al conectar. */
    private fun setAutojoin(net: Net, channel: String, entry: String?) {
        val key = Irc.lower(channel)
        val current = net.config.autojoin
        val without = current.filter { Irc.lower(it.substringBefore(' ')) != key }
        val next = if (entry == null) without else if (without.size == current.size) current + entry else current.map { if (Irc.lower(it.substringBefore(' ')) == key) entry else it }
        if (next == current) return
        net.config = net.config.copy(autojoin = next)
        val cfg = _config.value
        setConfig(cfg.copy(networks = cfg.networks.map { if (it.id == net.id) net.config else it }))
    }

    private fun isChannelName(net: Net, name: String): Boolean = net.client?.isChannel(name) ?: (name.startsWith("#") || name.startsWith("&"))

    // ───────────────────────── Líneas ─────────────────────────

    private fun add(
        b: Buf,
        kind: LineKind,
        text: String,
        nick: String = "",
        prefix: String = "",
        self: Boolean = false,
        highlight: Boolean = false,
        time: Long = clock(),
        history: Boolean = false,
        msgid: String = "",
        noise: Boolean = false,
        talker: Boolean = false,
        detail: String = "",
        store: Boolean = true,
    ): ChatLine? {
        if (msgid.isNotEmpty() && !b.msgids.add(msgid)) return null
        // Sin matrícula (o si es un suceso, que no todos los servidores la ponen en directo) se reconoce por parecido.
        if (history && (msgid.isEmpty() || !kind.isMessage) && repeated(b, kind, nick, text, time)) return null
        val line = ChatLine(nextId++, time, kind, text, nick, prefix, self, highlight, history, msgid, noise, talker, detail)
        val last = b.lines.lastOrNull()
        if (history && last != null && time < last.time) {
            var i = b.lines.size
            while (i > 0 && b.lines[i - 1].time > time) i--
            b.lines.add(i, line)
        } else {
            b.lines.add(line)
        }
        if (b.lines.size > MAX_LINES) b.lines.subList(0, b.lines.size - KEEP_LINES).clear()
        val newest = b.lines.last() === line
        if (kind.isMessage || kind == LineKind.KICK) {
            if (newest || b.preview == null || time >= (b.preview?.time ?: 0)) b.preview = line
            if (kind.isMessage && time > b.lastTime) {
                b.lastTime = time
                sortTimes[b.id] = 0L
            }
            chatsDirty = true
        }
        val fresh = !history || time > b.lastRead
        if (kind.isMessage && !self && fresh && b.kind != BufferKind.STATUS) {
            if (activeId == b.id) {
                markRead(b)
            } else {
                // Lo anterior a este mensaje ya estaba visto: aquí va la raya de «mensajes nuevos».
                if (b.unread == 0) b.readMarker = line.id - 1
                b.unread++
                // En un privado todo va dirigido a ti: «mención» solo tiene sentido en los canales.
                if (highlight && b.kind == BufferKind.CHANNEL) b.mentions++
                if (time <= b.lastRead) {
                    b.lastRead = time - 1
                    stateChanged()
                }
                chatsDirty = true
            }
        }
        if (store) persist(b, line)
        touch(b)
        return line
    }

    /** ¿Está ya entre lo último del chat esta misma línea, con dos segundos de margen? */
    private fun repeated(b: Buf, kind: LineKind, nick: String, text: String, time: Long): Boolean {
        for (i in b.lines.size - 1 downTo maxOf(0, b.lines.size - REPEAT_SCAN)) {
            val l = b.lines[i]
            if (kotlin.math.abs(l.time - time) < 2000 && l.kind == kind && l.nick == nick && l.text == text) return true
        }
        return false
    }

    private fun info(b: Buf, text: String) = add(b, LineKind.INFO, text)

    private fun error(b: Buf, text: String) = add(b, LineKind.ERROR, text)

    private fun console(net: Net, text: String, kind: LineKind = LineKind.SERVER, time: Long = clock()) {
        val b = net.buffers[BufferId.STATUS] ?: return
        add(b, kind, text, time = time)
        if (b.lines.size > CONSOLE_LINES) b.lines.subList(0, b.lines.size - CONSOLE_LINES + 100).clear()
    }

    private fun active(net: Net): Buf? = activeId?.takeIf { it.network == net.id }?.let { net.buffers[it.key] }

    /** Dónde enseñar algo que no pertenece a ningún chat concreto: el que se está viendo, o la consola. */
    private fun here(net: Net): Buf = active(net) ?: net.buffers.getValue(BufferId.STATUS)

    // ───────────────────────── Conexiones ─────────────────────────

    /** El usuario pide esta red (o hace algo que lo implica, como entrar en uno de sus canales). */
    private fun turnOn(net: Net) {
        // Con una red en marcha, las que están paradas dejan de estar a la vista: siguen guardadas en «Redes».
        for (other in nets.values) if (other !== net && !other.wanted) setAside(other)
        connectNet(net)
        powerChanged()
    }

    /** Aparta una red: deja de estar a la vista y, como se ha dejado a propósito, tampoco conectará sola al abrir la app. */
    private fun setAside(net: Net) {
        net.aside = true
        net.off = true
    }

    /** El usuario desconecta esta red: no volverá a conectar sola. */
    private fun turnOff(net: Net, message: String) {
        net.off = true
        // Si era la única en marcha, sus chats siguen a la vista (para leerlos y volver a conectar); si no, se aparta.
        net.aside = nets.values.any { it !== net && it.wanted }
        stop(net, message)
        powerChanged()
    }

    private fun stop(net: Net, message: String) {
        net.wanted = false
        net.retryJob?.cancel()
        net.retryJob = null
        net.retryAt = 0
        net.error = ""
        if (drop(net, message)) console(net, "Desconectado de ${net.config.name}.")
        net.state = ConnState.DISCONNECTED
    }

    /**
     * Suelta la conexión de la red despidiéndose del servidor. La red se queda sin conexión al momento (el estado no
     * espera a que el servidor cierre); la conexión vieja termina de despedirse por su cuenta, y [connectNet] espera
     * a que acabe antes de abrir otra.
     */
    private fun drop(net: Net, message: String): Boolean {
        val c = net.client ?: return false
        net.client = null
        net.state = ConnState.DISCONNECTED
        net.leaving = c
        c.quit(message)
        offline(net)
        return true
    }

    /** Lo que se ha dejado encendido o apagado se guarda al momento: tiene que sobrevivir a que Android cierre la app. */
    private fun powerChanged() {
        saveState()
        netsDirty = true
        chatsDirty = true
    }

    /** Que no se quede todo apartado (al quitar la red en la que se estaba, por ejemplo): entonces se enseña lo que hay. */
    private fun showSomething() {
        if (nets.isEmpty() || nets.values.any { !it.aside }) return
        for (net in nets.values) net.aside = false
        netsDirty = true
        chatsDirty = true
    }

    private fun connectNet(net: Net, resetBackoff: Boolean = true) {
        net.wanted = true
        // Una red en marcha ni está apagada ni apartada.
        if (net.off || net.aside) {
            net.off = false
            net.aside = false
            chatsDirty = true
            stateChanged()
        }
        if (resetBackoff) net.attempts = 0
        net.retryJob?.cancel()
        net.retryJob = null
        net.retryAt = 0
        if (net.client != null) return
        if (net.leaving?.closed == false) {
            // La conexión anterior aún se está despidiendo (como mucho, segundo y medio): se conecta en cuanto acabe.
            if (net.state != ConnState.CONNECTING) {
                net.state = ConnState.CONNECTING
                netsDirty = true
                for (b in net.buffers.values) touch(b)
            }
            return
        }
        net.leaving = null
        val nick = net.config.nick.ifEmpty { settings.nick }.ifEmpty { "Onda" + Random.nextInt(1000, 9999) }
        net.nick = nick
        net.state = ConnState.CONNECTING
        val user = Identity.cleanUser(net.config.username.ifEmpty { settings.username }).ifEmpty { Identity.DEFAULT_USER }
        val real = Identity.cleanText(net.config.realname.ifEmpty { settings.realname }, Identity.REALNAME_MAX).trim()
        // El certificado de la red se presenta siempre que la conexión sea cifrada; para qué sirve lo decide el servidor.
        val identity = if (net.config.tls) clientIdentity(net.config.cert) else null
        val client = IrcClient(net.config, nick, user, real, transports, scope, io, Link(net), altNick = Nicks.clean(settings.altNick), identity = identity)
        net.client = client
        console(net, "Conectando a ${net.config.host}…")
        // Si algo de lo guardado no se va a usar, se dice antes: así se entiende lo que el servidor conteste después.
        if (net.config.cert.isNotEmpty()) {
            if (!net.config.tls) console(net, "Esta red tiene un certificado, pero solo se presenta en conexiones cifradas: activa el cifrado en los datos de la red.", LineKind.ERROR)
            else if (identity == null) console(net, "El certificado de esta red no se puede usar (ya no está guardado o su clave no se puede abrir): se conecta sin él.", LineKind.ERROR)
        }
        if (lost.keys.any { it.startsWith("${net.id} ") }) {
            console(net, "Alguna contraseña guardada de esta red no se puede leer en este dispositivo: vuelve a escribirla en los datos de la red.", LineKind.ERROR)
        }
        client.start()
        netsDirty = true
        for (b in net.buffers.values) touch(b)
    }

    private fun clientIdentity(fp: String): ClientIdentity? {
        if (fp.isEmpty()) return null
        return runCatching { certs.identity(fp)?.let { Certs.client(it) } }.getOrNull()
    }

    /** Corta la conexión de una red y la abre de nuevo (han cambiado sus datos o la identidad). */
    private fun restart(net: Net) {
        drop(net, settings.quitMessage)
        net.state = ConnState.DISCONNECTED
        connectNet(net)
    }

    /** La red se ha quedado sin conexión: ya no se está dentro de ningún canal y lo que estaba a medias se pierde. */
    private fun offline(net: Net) {
        net.batches.clear()
        net.away = false
        net.umodes = ""
        net.operAsked = null
        net.operGranted = null
        net.operDropAt = 0
        net.certUnknown = false
        wantNick(net, "")
        if (net.list != null) {
            net.list = null
            net.listJob?.cancel()
            setList(net, (_lists.value[net.id] ?: ChannelListState()).copy(loading = false, retryAt = 0, need = 0, error = "Se ha cortado la conexión."))
        }
        for (b in net.buffers.values) {
            if (b.kind == BufferKind.CHANNEL) {
                b.joined = false
                b.joining = false
                b.names = null
                if (b.users.isNotEmpty()) {
                    b.users.clear()
                    b.usersDirty = true
                }
            }
            if (b.pending.isNotEmpty()) {
                b.pending.clear()
                error(b, "Se cortó la conexión: puede que tu último mensaje no haya llegado.")
            }
            touch(b)
        }
    }

    private fun scheduleRetry(net: Net) {
        net.retryJob?.cancel()
        net.retryJob = null
        if (!online) {
            net.retryAt = 0
            net.error = WAITING_NETWORK
            return
        }
        val wait = retryDelays[minOf(net.attempts, retryDelays.size - 1)]
        net.attempts++
        net.retryAt = clock() + wait
        net.retryJob = scope.launch {
            delay(wait)
            net.retryJob = null
            net.retryAt = 0
            if (net.wanted && net.client == null && nets[net.id] === net) connectNet(net, resetBackoff = false)
            flush()
        }
    }

    private inner class Link(private val net: Net) : IrcClient.Listener {
        override fun onRegistered(client: IrcClient) {
            if (net.client !== client) return
            net.state = ConnState.CONNECTED
            net.nick = client.nick
            net.error = ""
            net.attempts = 0
            console(net, "Conectado a ${net.config.name} como ${client.nick}.")
            val want = net.config.nick.ifEmpty { settings.nick }
            wantNick(net, "")
            if (want.isNotEmpty() && !Nicks.same(client.nick, want)) {
                if (!Nicks.same(client.wanted, want)) {
                    // Se cambió el apodo mientras se conectaba.
                    wantNick(net, want)
                    client.send(Irc.format("NICK", listOf(want)))
                } else if (client.collided) {
                    wantNick(net, want)
                    console(net, "El apodo «$want» está ocupado: de momento eres «${client.nick}». Onda lo recuperará en cuanto quede libre.")
                }
            }
            loginNotes(net, client)
            netsDirty = true
            chatsDirty = true
            for (b in net.buffers.values) touch(b)
        }

        override fun onReady(client: IrcClient) {
            if (net.client !== client) return
            net.readyAt = clock()
            readSupport(net, client)
            val entries = net.config.autojoin
            var i = 0
            while (i < entries.size) {
                val group = entries.subList(i, minOf(entries.size, i + 8))
                val names = group.joinToString(",") { it.substringBefore(' ') }
                val keys = group.map { it.substringAfter(' ', "") }
                client.send(if (keys.any { it.isNotEmpty() }) "JOIN $names ${keys.joinToString(",") { it.ifEmpty { "x" } }}" else "JOIN $names")
                for (e in group) net.buffers[Irc.lower(e.substringBefore(' '))]?.let {
                    it.joining = true
                    touch(it)
                }
                i += 8
            }
            if (hasHistory(client)) {
                for (b in net.buffers.values) if (b.kind == BufferKind.QUERY) askHistory(client, b)
            }
            autoOper(net, client)
        }

        override fun onMessage(client: IrcClient, msg: IrcMessage) {
            if (net.client !== client) return
            try {
                incoming(net, client, msg)
            } catch (e: Exception) {
                onError(e)
            }
        }

        override fun onBatch(client: IrcClient) = flush()

        override fun onClosed(client: IrcClient, reason: String, error: Boolean) {
            if (net.leaving === client) {
                // La conexión anterior ha terminado de despedirse: si se estaba esperando para abrir otra, ya se puede.
                net.leaving = null
                if (net.wanted && net.client == null && net.state == ConnState.CONNECTING && nets[net.id] === net) connectNet(net, resetBackoff = false)
                return
            }
            if (net.client !== client) return
            net.client = null
            net.state = ConnState.DISCONNECTED
            offline(net)
            if (reason.isNotEmpty()) console(net, reason, if (error) LineKind.ERROR else LineKind.SERVER)
            if (net.wanted && nets[net.id] === net) {
                net.error = if (error) reason else ""
                scheduleRetry(net)
            } else {
                net.error = ""
            }
            netsDirty = true
            chatsDirty = true
        }
    }

    // ───────────────────────── Certificado y operador de red ─────────────────────────

    /** Al entrar: cuenta cómo ha ido el inicio de sesión si no ha sido lo esperado. */
    private fun loginNotes(net: Net, client: IrcClient) {
        val external = IrcClient.SaslMech.EXTERNAL
        val add = "/msg NickServ CERT ADD ${net.config.cert}"
        val done = client.saslDone
        var bad = true
        val text = when {
            done == external -> return
            done != null && external in client.saslRejected -> {
                bad = false
                net.certUnknown = true
                "Esta red aún no conoce tu certificado: se ha iniciado sesión con la contraseña. Puedes darlo de alta en tu cuenta desde las opciones de la red, o escribiendo $add"
            }
            done != null && client.externalUnsupported -> {
                bad = false
                "Este servidor no admite iniciar sesión con certificado: se ha iniciado sesión con la contraseña."
            }
            done != null -> return
            client.saslRejected.lastOrNull() == external ->
                "El servidor no ha reconocido tu certificado para iniciar sesión. Para darlo de alta, inicia sesión con tu contraseña y escribe: $add"
            client.saslFailed -> "No se ha podido iniciar sesión con la cuenta «${net.config.saslAccount}». Revisa el nombre y la contraseña en los datos de la red."
            // Una red sin cuentas (o sin entrar en ellas al conectar): no es que el certificado haya fallado.
            client.externalUnsupported && !client.saslOffered -> {
                bad = false
                "Esta red no ofrece iniciar sesión al conectar: tu certificado se presenta igualmente, pero no hay cuenta en la que entrar con él."
            }
            client.externalUnsupported -> "Este servidor no admite iniciar sesión con certificado."
            else -> return
        }
        console(net, text, if (bad) LineKind.ERROR else LineKind.SERVER)
        if (bad) _events.tryEmit(EngineEvent.Message(text.substringBefore(" Para darlo de alta")))
    }

    /** Los datos con los que una red pide el estado de operador (para saber si los ya rechazados han cambiado). */
    private fun operKey(cfg: NetworkConfig): String = listOf(cfg.operName, cfg.operPassword, if (cfg.tls) cfg.cert else "").joinToString("\n")

    private fun operAsked(net: Net): OperAsk? = net.operAsked?.takeIf { clock() - it.at < OPER_REPLY_WINDOW }

    /**
     * Pide el estado de operador de red. Si los datos son los guardados en la red, [stored] permite recordar un
     * rechazo y no volver a pedirlo en cada reconexión: cada intento fallido queda anotado en el servidor.
     */
    private fun sendOper(net: Net, client: IrcClient, name: String, password: String, auto: Boolean, stored: Boolean) {
        val ask = OperAsk(clock(), auto, if (stored) operKey(net.config) else "")
        net.operAsked = ask
        client.send(Irc.format("OPER", if (password.isEmpty()) listOf(name) else listOf(name, password)))
        // UnrealIRCd rechaza algunas peticiones solo con un aviso, sin número de error (la clase de operador está
        // mal puesta en el servidor, la conexión no es segura…): si no llega otra respuesta, se cuenta lo que haya dicho.
        scope.launch {
            delay(operSilence)
            if (net.operAsked !== ask || net.client !== client || !client.registered) return@launch
            operSilent(net, ask)
            flush()
        }
    }

    /** Ha pasado el plazo sin que el servidor conteste a un OPER con un sí o con un error. */
    private fun operSilent(net: Net, ask: OperAsk) {
        net.operAsked = null
        if (net.oper) return
        val said = ask.said.firstOrNull().orEmpty().trimStart('*', ' ').trimEnd('.', ' ')
        // Sin una palabra del servidor no se sabe si es un no o un retraso: eso no se recuerda como rechazo.
        if (said.isNotEmpty() && ask.key.isNotEmpty() && ask.key != net.operGranted) net.operRejected = ask.key
        val again = if (said.isNotEmpty() && ask.auto) " No se volverá a pedir al conectar hasta que cambies esos datos o escribas /oper." else ""
        val text = if (said.isEmpty()) "El servidor no ha contestado a tu petición de operador." else "$OPER_DENIED. Ha dicho: «$said».$again"
        add(here(net), LineKind.ERROR, text, store = false)
        _events.tryEmit(EngineEvent.Message(if (said.isEmpty()) text else "$OPER_DENIED."))
    }

    /**
     * Al terminar de entrar en una red con datos de operador se pide el estado, salvo que el servidor ya lo haya
     * dado él solo al ver el certificado (Ergo con «auto», UnrealIRCd con «auto-login») o que ya haya rechazado
     * estos mismos datos.
     */
    private fun autoOper(net: Net, client: IrcClient) {
        fun wanted(): Boolean = net.config.operName.isNotEmpty() && net.config.operAuto && net.operRejected != operKey(net.config)
        if (!wanted()) return
        scope.launch {
            delay(operDelay)
            if (net.client !== client || client.closed || !client.registered || net.oper || !wanted() || operAsked(net) != null) return@launch
            sendOper(net, client, net.config.operName, net.config.operPassword, auto = true, stored = true)
        }
    }

    /** /oper a secas usa los datos de operador guardados en la red; con argumentos, exactamente lo escrito. */
    private fun askOper(b: Buf, words: List<String>, rest: String) {
        val net = b.net
        val c = net.client?.takeIf { it.registered }
        val name = words.firstOrNull() ?: net.config.operName
        when {
            c == null -> error(b, "No hay conexión con ${net.config.name}.")
            name.isEmpty() -> error(b, "Así se usa: /oper nombre [contraseña] (o guarda tu nombre de operador en los datos de esta red y escribe solo /oper)")
            net.oper -> info(b, "Ya eres operador de esta red.")
            else -> sendOper(net, c, name, if (words.isEmpty()) net.config.operPassword else rest, auto = false, stored = words.isEmpty())
        }
    }

    /** Apunta los modos de usuario propios; si con ellos se gana o se pierde el estado de operador, lo cuenta. */
    private fun setUmodes(net: Net, modes: String, time: Long) {
        val was = net.oper
        net.umodes = modes
        if (was == net.oper) return
        netsDirty = true
        val asked = operAsked(net)
        when {
            !net.oper -> {
                console(net, OPER_GONE, time = time)
                // Si lo acaba de pedir el usuario, se le confirma donde esté mirando.
                if (net.operDropAt > 0 && clock() - net.operDropAt < OPER_REPLY_WINDOW) _events.tryEmit(EngineEvent.Message(OPER_GONE))
                net.operDropAt = 0
            }
            // Si se acaba de pedir a mano, la respuesta va donde se está mirando.
            asked != null && !asked.auto -> {
                info(here(net), OPER_GRANTED)
                _events.tryEmit(EngineEvent.Message(OPER_GRANTED))
            }
            else -> console(net, OPER_GRANTED, time = time)
        }
    }

    /** El servidor cambia los modos de usuario propios («+o» es el estado de operador). */
    private fun onUserMode(net: Net, change: String, time: Long) {
        val set = LinkedHashSet<Char>()
        for (ch in net.umodes) set.add(ch)
        var adding = true
        var other = false
        for (ch in change) {
            when {
                ch == '+' -> adding = true
                ch == '-' -> adding = false
                ch.isLetter() -> {
                    if (adding) set.add(ch) else set.remove(ch)
                    if (ch != 'o') other = true
                }
            }
        }
        setUmodes(net, set.joinToString(""), time)
        if (other) console(net, "Cambian tus modos de usuario: $change", time = time)
    }

    /** La respuesta del servidor a un OPER. Devuelve true si [msg] lo era (y ya se ha contado). */
    private fun operReply(net: Net, msg: IrcMessage, time: Long): Boolean {
        val asked = operAsked(net)
        when (msg.command) {
            "381" -> {
                if (!net.oper) setUmodes(net, net.umodes + 'o', time)
                if (asked != null && asked.key.isNotEmpty()) net.operGranted = asked.key
                net.operAsked = null
                net.operRejected = null
                return true
            }
            // 491: no hay operador con ese nombre para ti. 464: contraseña (o certificado) incorrectos; también lo
            // usa el servidor para su propia contraseña de entrada, así que solo cuenta si se acaba de pedir.
            "491" -> Unit
            "464" -> if (asked == null) return false
            else -> return false
        }
        net.operAsked = null
        // Con estos mismos datos ya lo ha dado en esta conexión: no están mal. Hay servidores que hacen esperar
        // entre un OPER y el siguiente (Ergo contesta «You must wait…»), y eso no es un rechazo que recordar.
        val worked = asked != null && asked.key.isNotEmpty() && asked.key == net.operGranted
        if (asked != null && asked.key.isNotEmpty() && !worked) net.operRejected = asked.key
        val said = (if (msg.params.size >= 2) msg.last else "").trimEnd('.', ' ')
        val check = when {
            worked -> "Con estos mismos datos te lo ha dado hace un momento: espera un poco y vuelve a pedirlo."
            net.config.tls && net.config.cert.isNotEmpty() ->
                "Comprueba con quien administra la red tu nombre de operador y que la huella de tu certificado es la que tiene dada de alta."
            else -> "Comprueba el nombre y la contraseña de operador."
        }
        val again = if (asked?.auto == true) " No se volverá a pedir al conectar hasta que cambies esos datos o escribas /oper." else ""
        add(here(net), LineKind.ERROR, "$OPER_DENIED${if (said.isEmpty()) "" else " ($said)"}. $check$again", time = time, store = false)
        _events.tryEmit(EngineEvent.Message("$OPER_DENIED."))
        return true
    }

    // ───────────────────────── Recuperar el apodo ─────────────────────────

    /** Apunta (o borra, con [nick] vacío) el apodo que se quiere tener en la red y ahora mismo no se tiene. */
    private fun wantNick(net: Net, nick: String) {
        if (net.regain != nick) netsDirty = true
        net.regain = nick
        net.regainTries = 0
        net.regainTicks = 0
        net.regainAsked = 0
        net.regainPending = 0
    }

    /** Pide el apodo pendiente. Lo hace el motor por su cuenta, así que si no sale no se molesta con el error. */
    private fun tryRegain(net: Net) {
        val c = net.client?.takeIf { it.registered } ?: return
        if (net.regain.isEmpty() || net.regainTries >= REGAIN_TRIES) return
        net.regainTries++
        net.regainPending++
        c.send(Irc.format("NICK", listOf(net.regain)))
    }

    /**
     * Pregunta al servidor si el apodo pendiente sigue ocupado. Al principio a menudo (lo normal es que lo tenga
     * nuestra conexión anterior, que el servidor tarda unos minutos en dar por muerta) y luego de tarde en tarde.
     */
    private fun regainTick(net: Net) {
        val c = net.client?.takeIf { it.registered } ?: return
        if (net.regain.isEmpty() || net.regainTries >= REGAIN_TRIES) return
        net.regainTicks++
        if (net.regainTicks > REGAIN_EAGER && net.regainTicks % REGAIN_SLOW != 0) return
        net.regainAsked++
        c.sendLater(Irc.format("ISON", listOf(net.regain)))
    }

    /** Las respuestas a esas preguntas e intentos no se enseñan. Devuelve true si [msg] era una de ellas. */
    private fun regainReply(net: Net, msg: IrcMessage): Boolean {
        if (net.regain.isEmpty()) return false
        when (msg.command) {
            "303" -> {
                if (net.regainAsked <= 0) return false
                val online = (if (msg.params.size >= 2) msg.last else "").split(' ').filter { it.isNotEmpty() }
                if (online.any { !Nicks.same(it, net.regain) }) return false
                net.regainAsked--
                if (online.isEmpty()) tryRegain(net)
                return true
            }
            "432", "433", "436", "437", "438" -> {
                if (net.regainPending <= 0 || !Nicks.same(msg.param(1), net.regain)) return false
                net.regainPending--
                // Si el servidor no admite ese apodo, no tiene sentido insistir.
                if (msg.command == "432") wantNick(net, "")
                return true
            }
        }
        return false
    }

    private fun readSupport(net: Net, client: IrcClient) {
        net.prefix = PrefixInfo.parse(client.isupport["PREFIX"])
        net.groups = ModeGroups.parse(client.isupport["CHANMODES"])
    }

    private fun hasHistory(client: IrcClient): Boolean = client.has("draft/chathistory") || client.has("chathistory")

    private fun askHistory(client: IrcClient, b: Buf) {
        val last = b.lines.lastOrNull { it.kind.isMessage }?.time
        val line = if (last == null) "CHATHISTORY LATEST ${b.title} * $HISTORY_FIRST" else "CHATHISTORY LATEST ${b.title} timestamp=${Text.iso(last + 1)} $HISTORY_CATCHUP"
        // Lo primero, ponerse al día en el chat que se está mirando.
        if (activeId == b.id) client.sendNow(line) else client.send(line)
    }

    private fun joinChannel(net: Net, channel: String, key: String, open: Boolean) {
        val name = channel.trim().let { if (isChannelName(net, it)) it else "#$it" }
        if (name.length < 2 || name.contains(' ') || name.contains(',')) return
        val b = buf(net, name, BufferKind.CHANNEL)
        setAutojoin(net, name, if (key.isEmpty()) name else "$name $key")
        val c = net.client
        if (c != null && c.registered) {
            if (!b.joined) {
                b.joining = true
                c.send(Irc.format("JOIN", if (key.isEmpty()) listOf(name) else listOf(name, key)))
            }
        } else if (!net.wanted) {
            turnOn(net)
        }
        touch(b)
        if (open) _events.tryEmit(EngineEvent.OpenChat(b.id))
    }

    private fun mode(b: Buf, change: String, params: List<String>) {
        val c = b.net.client ?: return
        for (line in Modes.modeLines(b.title, change, params, Modes.modesPerLine(c.isupport))) c.send(line)
    }

    private fun askWhois(net: Net, nick: String) {
        val c = net.client
        if (c == null || !c.registered) {
            _whois.value = WhoisInfo(nick, loading = false, found = false)
            return
        }
        _whois.value = WhoisInfo(nick, loading = true)
        c.send("WHOIS $nick $nick")
        net.whoisJob?.cancel()
        net.whoisJob = scope.launch {
            delay(WHOIS_TIMEOUT)
            val w = _whois.value
            if (w != null && w.loading && Nicks.same(w.nick, nick)) _whois.value = w.copy(loading = false, found = w.user.isNotEmpty())
        }
    }

    private fun askList(net: Net) {
        val c = net.client
        if (c == null || !c.registered) {
            setList(net, ChannelListState(error = "No hay conexión con ${net.config.name}."))
            return
        }
        if (net.list != null) return
        net.list = ArrayList()
        net.listRetried = false
        setList(net, (_lists.value[net.id] ?: ChannelListState()).copy(loading = true, received = 0, error = "", retryAt = 0, need = 0))
        c.send("LIST")
        net.listJob?.cancel()
        net.listJob = scope.launch { watchList(net) }
    }

    /** Si el servidor no contesta o deja la lista a medias, no se espera para siempre. */
    private suspend fun watchList(net: Net) {
        var seen = -1
        while (net.list != null) {
            delay(LIST_TIMEOUT)
            val got = net.list?.size ?: break
            if (got == seen) {
                listFailed(net, "El servidor no ha enviado la lista de canales.")
                break
            }
            seen = got
        }
    }

    private fun listFailed(net: Net, why: String) {
        net.list = null
        setList(net, (_lists.value[net.id] ?: ChannelListState()).copy(loading = false, retryAt = 0, need = 0, error = why))
    }

    /**
     * Lo que contesta un servidor que no quiere dar la lista de canales pedida. Devuelve true si no hay nada más
     * que enseñar (ya se ha contado aquí con otras palabras).
     */
    private fun listReply(net: Net, client: IrcClient, msg: IrcMessage, time: Long): Boolean {
        if (net.list == null) return false
        when (msg.command) {
            // UnrealIRCd, tal como viene, no da la lista a quien acaba de llegar («debes llevar conectado al menos
            // 60 segundos…»), y lo dice como si no conociera la orden. Se espera lo que falte y se pide sola, una vez.
            "421" -> {
                if (!msg.param(1).equals("LIST", ignoreCase = true)) return false
                val need = NUMBER.find(msg.last)?.value?.toIntOrNull() ?: 0
                if (need !in 1..LIST_WAIT_MAX || net.listRetried) {
                    net.listJob?.cancel()
                    listFailed(net, "Esta red no deja pedir la lista de canales ahora. El servidor dice: ${msg.last}")
                    return false
                }
                net.listRetried = true
                val here = ((clock() - net.readyAt) / 1000).coerceIn(0, need.toLong()).toInt()
                val left = need - here + 1
                setList(net, (_lists.value[net.id] ?: ChannelListState()).copy(loading = true, received = 0, error = "", retryAt = clock() + left * 1000L, need = need))
                console(net, "Esta red no da la lista de canales hasta llevar $need s conectado: se pedirá sola dentro de $left s.", time = time)
                net.listJob?.cancel()
                net.listJob = scope.launch {
                    delay(left * 1000L)
                    if (net.client !== client || !client.registered || net.list == null) return@launch
                    setList(net, (_lists.value[net.id] ?: ChannelListState()).copy(retryAt = 0, need = 0))
                    client.send("LIST")
                    watchList(net)
                }
                return true
            }
            // «Usado hace poco, espera» (Libera y parecidos).
            "263" -> if (msg.params.size <= 2 || msg.param(1).equals("LIST", ignoreCase = true)) {
                net.listJob?.cancel()
                listFailed(net, "La red pide esperar un poco antes de volver a pedir la lista de canales. Prueba dentro de un momento.")
            }
            "481" -> {
                net.listJob?.cancel()
                listFailed(net, "Esta red solo enseña la lista de canales a sus operadores.")
            }
            "416" -> {
                net.listJob?.cancel()
                listFailed(net, "La red no ha enviado la lista de canales: es demasiado larga para pedirla entera.")
            }
        }
        return false
    }

    private fun setList(net: Net, state: ChannelListState) {
        _lists.value = _lists.value + (net.id to state)
    }

    private fun ignored(nick: String, userhost: String): Boolean {
        val list = settings.ignore
        if (list.isEmpty()) return false
        val full = "$nick!$userhost"
        return list.any { if (Modes.isMask(it)) Text.glob(it, full) else Nicks.same(it, nick) }
    }

    private fun me(net: Net, nick: String): Boolean = Irc.lower(nick) == Irc.lower(net.nick)

    private fun chan(net: Net, name: String): Buf? = net.buffers[Irc.lower(name)]?.takeIf { it.kind == BufferKind.CHANNEL }

    private fun talker(b: Buf, nick: String, time: Long): Boolean {
        val t = b.talkers[Irc.lower(nick)] ?: return false
        return time - t <= TALKER_WINDOW
    }

    private fun sortPrefix(net: Net, prefix: String): String {
        val order = net.prefix.chars
        return prefix.toSet().sortedBy { val i = order.indexOf(it); if (i < 0) 99 else i }.joinToString("")
    }

    // ───────────────────────── Lo que llega del servidor ─────────────────────────

    private fun incoming(net: Net, client: IrcClient, msg: IrcMessage) {
        val time = Text.serverTime(msg.tags["time"]) ?: clock()
        val past = msg.tags["batch"]?.let { net.batches[it] }?.takeIf { it.history }
        if (past != null && msg.command != "PRIVMSG" && msg.command != "NOTICE" && msg.command != "BATCH") {
            onPast(net, msg, time, past)
            return
        }
        when (msg.command) {
            "PRIVMSG", "NOTICE" -> onText(net, client, msg, time, past)
            "JOIN" -> onJoin(net, client, msg, time)
            "PART" -> onPart(net, msg, time)
            "QUIT" -> onQuit(net, msg, time)
            "KICK" -> onKick(net, msg, time)
            "NICK" -> onNick(net, msg, time)
            "MODE" -> onMode(net, client, msg, time)
            "TOPIC" -> chan(net, msg.param(0))?.let { b ->
                b.topic = msg.param(1)
                add(b, LineKind.TOPIC, topicText(me(net, msg.nick), msg.nick, b.topic), nick = msg.nick, time = time, msgid = msg.msgid)
            }
            "AWAY" -> {
                val away = msg.params.isNotEmpty() && msg.last.isNotEmpty()
                val key = Irc.lower(msg.nick)
                for (b in net.buffers.values) {
                    val u = b.users[key] ?: continue
                    if (u.away != away) {
                        u.away = away
                        b.usersDirty = true
                        touch(b)
                    }
                }
            }
            "CHGHOST" -> {
                val key = Irc.lower(msg.nick)
                for (b in net.buffers.values) b.users[key]?.host = "${msg.param(0)}@${msg.param(1)}"
            }
            "INVITE" -> {
                val target = msg.param(0)
                val channel = msg.param(1)
                if (me(net, target)) {
                    val text = "${msg.nick} te invita a entrar en $channel"
                    info(here(net), text)
                    _events.tryEmit(EngineEvent.Message(text))
                } else {
                    chan(net, channel)?.let { info(it, "${msg.nick} ha invitado a $target") }
                }
            }
            "BATCH" -> {
                val ref = msg.param(0)
                if (ref.startsWith("+")) net.batches[ref.substring(1)] = Batch(msg.param(1), msg.param(2)) else if (ref.startsWith("-")) net.batches.remove(ref.substring(1))
            }
            "ERROR" -> console(net, msg.last, LineKind.ERROR, time)
            "FAIL" -> console(net, msg.last, LineKind.ERROR, time)
            "WARN", "NOTE" -> console(net, msg.last, time = time)
            "ACCOUNT", "SETNAME", "TAGMSG", "PONG", "CAP", "AUTHENTICATE" -> Unit
            else -> if (msg.command.length == 3 && msg.command.all { it.isDigit() }) onNumeric(net, client, msg, time) else console(net, msg.raw, time = time)
        }
    }

    private fun onText(net: Net, client: IrcClient, msg: IrcMessage, time: Long, past: Batch?) {
        val notice = msg.command == "NOTICE"
        var target = msg.param(0)
        var text = msg.param(1)
        val from = msg.nick
        val userhost = if (msg.host.isNotEmpty()) "${msg.user}@${msg.host}" else ""
        val self = me(net, from)
        val history = past != null
        if (past != null && Irc.lower(from) == "histserv") {
            // Así cuenta Ergo los sucesos antiguos a quien no se los pide como tales: no es un mensaje de nadie.
            net.buffers[Irc.lower(past.target)]?.let { add(it, LineKind.INFO, text, time = time, history = true, msgid = msg.msgid) }
            return
        }
        val fromServer = msg.host.isEmpty() && (from.isEmpty() || from.contains('.'))
        if (target.length > 1 && target[0] in net.prefix.chars && client.isChannel(target.substring(1))) target = target.substring(1)
        val toChannel = client.isChannel(target)
        // Lo que diga el servidor mientras hay un OPER sin contestar puede ser la respuesta (véase sendOper).
        if (notice && fromServer && !toChannel && !history) operAsked(net)?.said?.let { if (it.size < 4) it.add(Formatting.strip(text)) }
        if (!self && !fromServer && ignored(from, userhost)) return

        var kind = if (notice) LineKind.NOTICE else LineKind.MSG
        if (text.length >= 2 && text[0] == '\u0001') {
            val body = text.trim('\u0001')
            val verb = body.substringBefore(' ').uppercase()
            val rest = body.substringAfter(' ', "")
            if (verb == "ACTION" && !notice) {
                kind = LineKind.ACTION
                text = rest
            } else {
                ctcp(net, client, from, verb, rest, notice, self || history)
                return
            }
        }

        val b: Buf = when {
            toChannel -> chan(net, target) ?: run {
                console(net, "[$target] $from: $text", time = time)
                return
            }
            fromServer || !client.registered -> {
                console(net, text, time = time)
                return
            }
            // El historial de un privado va a ese privado, se llamara como se llamara entonces cada uno.
            past != null && past.target.isNotEmpty() && !client.isChannel(past.target) && !me(net, past.target) -> query(net, past.target)
            self -> net.buffers[Irc.lower(target)] ?: if (notice) return else query(net, target)
            notice -> net.buffers[Irc.lower(from)] ?: active(net) ?: run {
                console(net, "$from: $text", time = time)
                return
            }
            else -> query(net, from)
        }
        val msgid = msg.msgid
        if (self && !history && matchEcho(b, kind, text, msgid, time)) return
        if (b.kind == BufferKind.QUERY && !self && b.title != from && Irc.lower(b.title) == Irc.lower(from)) b.title = from
        val user = if (toChannel) b.users[Irc.lower(from)] else null
        if (user != null && userhost.isNotEmpty()) user.host = userhost
        val fresh = !history || time > b.lastRead
        val highlight = !self && !notice && (b.kind == BufferKind.QUERY || Text.mentions(text, net.nick))
        if (toChannel && !notice) Irc.lower(from).let { key -> if (time > (b.talkers[key] ?: 0L)) b.talkers[key] = time }
        add(b, kind, text, nick = from, prefix = user?.prefix?.take(1) ?: "", self = self, highlight = highlight, time = time, history = history, msgid = msgid) ?: return
        if (highlight && fresh && activeId != b.id && !muted(b)) {
            val wanted = if (b.kind == BufferKind.QUERY) settings.notifyPrivates else settings.notifyMentions
            if (wanted) {
                val shown = Formatting.strip(text).let { if (kind == LineKind.ACTION) "$from $it" else it }
                _events.tryEmit(EngineEvent.Notify(b.id, b.title, net.config.name, from, shown, b.kind == BufferKind.QUERY, time))
            }
        }
    }

    /** El servidor nos devuelve un mensaje nuestro: se casa con la línea que ya enseñamos al enviarlo. */
    private fun matchEcho(b: Buf, kind: LineKind, text: String, msgid: String, time: Long): Boolean {
        if (b.pending.isEmpty()) return false
        var index = -1
        for (id in b.pending) {
            val i = b.lines.indexOfLast { it.id == id }
            if (i >= 0 && b.lines[i].kind == kind && b.lines[i].text == text) {
                index = i
                b.pending.remove(id)
                break
            }
        }
        if (index < 0) {
            val id = b.pending.removeAt(0)
            index = b.lines.indexOfLast { it.id == id }
            if (index < 0) return false
        }
        val line = b.lines[index].copy(kind = kind, text = text, msgid = msgid)
        b.lines[index] = line
        if (msgid.isNotEmpty()) b.msgids.add(msgid)
        if (b.preview?.id == line.id) b.preview = line
        persist(b, line.copy(time = time))
        touch(b)
        return true
    }

    private fun ctcp(net: Net, client: IrcClient, from: String, verb: String, rest: String, reply: Boolean, silent: Boolean) {
        if (silent) return
        if (reply) {
            console(net, "Respuesta de $from a $verb: $rest")
            return
        }
        console(net, "$from pregunta por $verb")
        val now = clock()
        while (net.ctcpTimes.isNotEmpty() && now - net.ctcpTimes.first() > 10_000) net.ctcpTimes.removeFirst()
        if (net.ctcpTimes.size >= 3) return
        val answer = when (verb) {
            "VERSION" -> "VERSION $clientVersion"
            "PING" -> "PING $rest"
            "TIME" -> "TIME " + java.util.Date(now).toString()
            else -> return
        }
        net.ctcpTimes.addLast(now)
        client.send(Irc.format("NOTICE", listOf(from, "\u0001$answer\u0001")))
    }

    /** Cómo se presenta la app cuando alguien pregunta qué programa usas. */
    @Volatile
    var clientVersion: String = "Onda IRC (Android)"

    private fun joinText(self: Boolean, nick: String, channel: String) = if (self) "Has entrado en $channel" else "$nick ha entrado"

    private fun partText(self: Boolean, nick: String, channel: String, reason: String) =
        if (self) "Has salido de $channel" else "$nick ha salido" + (if (reason.isNotEmpty()) " ($reason)" else "")

    private fun quitText(nick: String, reason: String): String {
        val why = reason.removePrefix("Quit: ").removePrefix("Quit:").trim()
        return "$nick se ha desconectado" + (if (why.isNotEmpty()) " ($why)" else "")
    }

    private fun kickText(net: Net, channel: String, by: String, target: String, reason: String): String {
        val tail = reason.takeIf { it.isNotEmpty() && it != target && it != by }?.let { " ($it)" } ?: ""
        return when {
            me(net, target) -> "$by te ha expulsado de $channel$tail"
            me(net, by) -> "Has expulsado a $target$tail"
            else -> "$by ha expulsado a $target$tail"
        }
    }

    private fun nickText(self: Boolean, old: String, new: String) = if (self) "Ahora tu apodo es $new" else "$old ahora es $new"

    private fun topicText(self: Boolean, nick: String, topic: String): String {
        val who = if (self) "Has" else "$nick ha"
        return if (topic.isEmpty()) "$who quitado el tema" else "$who cambiado el tema: $topic"
    }

    /**
     * Algo que pasó cuando no estabas (alguien entró, cambió el tema…) y que el servidor repite al pedirle el
     * historial. Se cuenta en el chat con las mismas palabras que en directo, pero no cambia nada de lo de ahora:
     * ni quién está, ni el tema, ni los modos.
     */
    private fun onPast(net: Net, msg: IrcMessage, time: Long, batch: Batch) {
        val b = net.buffers[Irc.lower(batch.target)]?.takeIf { it.kind == BufferKind.CHANNEL } ?: return
        val nick = msg.nick
        val self = me(net, nick)
        val userhost = if (msg.host.isNotEmpty()) "${msg.user}@${msg.host}" else ""
        val id = msg.msgid
        // Tus propias idas y venidas no aportan nada: lo que te perdiste ya está en el chat.
        if (self && (msg.command == "JOIN" || msg.command == "PART" || msg.command == "QUIT")) return
        when (msg.command) {
            "JOIN" -> add(b, LineKind.JOIN, joinText(false, nick, b.title), nick = nick, time = time, history = true, msgid = id, noise = true, talker = talker(b, nick, time), detail = userhost)
            "PART" -> add(b, LineKind.PART, partText(false, nick, b.title, msg.param(1)), nick = nick, time = time, history = true, msgid = id, noise = true, talker = talker(b, nick, time), detail = userhost)
            "QUIT" -> add(b, LineKind.QUIT, quitText(nick, msg.param(0)), nick = nick, time = time, history = true, msgid = id, noise = true, talker = talker(b, nick, time), detail = userhost)
            "KICK" -> add(b, LineKind.KICK, kickText(net, b.title, nick, msg.param(1), msg.param(2)), nick = nick, time = time, history = true, msgid = id)
            "NICK" -> {
                val new = msg.param(0)
                val mine = me(net, new)
                if (new.isNotEmpty()) add(b, LineKind.NICK, nickText(mine, nick, new), nick = new, self = mine, time = time, history = true, msgid = id, noise = !mine, talker = talker(b, nick, time))
            }
            "TOPIC" -> add(b, LineKind.TOPIC, topicText(self, nick, msg.param(1)), nick = nick, time = time, history = true, msgid = id)
            "MODE" -> {
                val setter = nick.ifEmpty { msg.prefix }
                add(b, LineKind.MODE, Modes.describe(setter, msg.param(1), msg.params.drop(2), { me(net, it) }, net.groups, net.prefix.modes), nick = setter, time = time, history = true, msgid = id)
            }
        }
    }

    private fun onJoin(net: Net, client: IrcClient, msg: IrcMessage, time: Long) {
        val name = msg.param(0)
        val nick = msg.nick
        val userhost = "${msg.user}@${msg.host}"
        if (me(net, nick)) {
            val b = buf(net, name, BufferKind.CHANNEL)
            b.title = name
            b.joined = true
            b.joining = false
            b.names = null
            b.users.clear()
            b.users[Irc.lower(nick)] = User(nick, host = userhost)
            b.usersDirty = true
            if (net.config.autojoin.none { Irc.lower(it.substringBefore(' ')) == Irc.lower(name) }) setAutojoin(net, name, name)
            if (hasHistory(client)) askHistory(client, b)
            client.sendLater("MODE $name")
            add(b, LineKind.JOIN, joinText(true, nick, name), nick = nick, self = true, time = time, msgid = msg.msgid, noise = true)
            chatsDirty = true
            return
        }
        val b = chan(net, name) ?: return
        b.users[Irc.lower(nick)] = User(nick, host = userhost)
        b.usersDirty = true
        add(b, LineKind.JOIN, joinText(false, nick, name), nick = nick, time = time, msgid = msg.msgid, noise = true, talker = talker(b, nick, time), detail = userhost)
    }

    private fun onPart(net: Net, msg: IrcMessage, time: Long) {
        val b = chan(net, msg.param(0)) ?: return
        val nick = msg.nick
        val reason = msg.param(1)
        if (me(net, nick)) {
            b.joined = false
            b.joining = false
            b.users.clear()
            b.usersDirty = true
            add(b, LineKind.PART, partText(true, nick, b.title, reason), nick = nick, self = true, time = time, msgid = msg.msgid)
            chatsDirty = true
            return
        }
        b.users.remove(Irc.lower(nick))
        b.usersDirty = true
        add(
            b, LineKind.PART, partText(false, nick, b.title, reason),
            nick = nick, time = time, msgid = msg.msgid, noise = true, talker = talker(b, nick, time), detail = "${msg.user}@${msg.host}",
        )
    }

    private fun onQuit(net: Net, msg: IrcMessage, time: Long) {
        val nick = msg.nick
        if (me(net, nick)) return
        if (net.regain.isNotEmpty() && Nicks.same(nick, net.regain)) tryRegain(net)
        val key = Irc.lower(nick)
        val text = quitText(nick, msg.param(0))
        for (b in net.buffers.values) {
            if (b.kind == BufferKind.CHANNEL) {
                if (b.users.remove(key) == null) continue
                b.usersDirty = true
                add(b, LineKind.QUIT, text, nick = nick, time = time, msgid = msg.msgid, noise = true, talker = talker(b, nick, time), detail = "${msg.user}@${msg.host}")
            } else if (b.kind == BufferKind.QUERY && b.id.key == key) {
                add(b, LineKind.QUIT, "$nick se ha desconectado", nick = nick, time = time, store = false)
            }
        }
    }

    private fun onKick(net: Net, msg: IrcMessage, time: Long) {
        val b = chan(net, msg.param(0)) ?: return
        val target = msg.param(1)
        val by = msg.nick
        val text = kickText(net, b.title, by, target, msg.param(2))
        if (me(net, target)) {
            b.joined = false
            b.joining = false
            b.users.clear()
            b.usersDirty = true
            add(b, LineKind.KICK, text, nick = by, time = time, msgid = msg.msgid)
            if (activeId != b.id) _events.tryEmit(EngineEvent.Message(text))
            chatsDirty = true
        } else {
            b.users.remove(Irc.lower(target))
            b.usersDirty = true
            add(b, LineKind.KICK, text, nick = by, time = time, msgid = msg.msgid)
        }
    }

    private fun onNick(net: Net, msg: IrcMessage, time: Long) {
        val old = msg.nick
        val new = msg.param(0)
        if (new.isEmpty()) return
        val oldKey = Irc.lower(old)
        val newKey = Irc.lower(new)
        val self = me(net, old)
        if (self) {
            net.nick = new
            netsDirty = true
            if (net.regain.isNotEmpty() && Nicks.same(new, net.regain)) wantNick(net, "")
        } else if (net.regain.isNotEmpty() && Nicks.same(old, net.regain) && !Nicks.same(new, net.regain)) {
            tryRegain(net)
        }
        var shown = false
        for (b in net.buffers.values.toList()) {
            if (b.kind != BufferKind.CHANNEL) {
                if (self) touch(b)
                continue
            }
            val u = b.users.remove(oldKey) ?: continue
            u.nick = new
            b.users[newKey] = u
            b.usersDirty = true
            b.talkers.remove(oldKey)?.let { b.talkers[newKey] = it }
            shown = true
            add(b, LineKind.NICK, nickText(self, old, new), nick = new, self = self, time = time, msgid = msg.msgid, noise = !self, talker = !self && talker(b, new, time))
        }
        if (self && !shown) console(net, nickText(true, old, new), time = time)
        if (!self) renameQuery(net, old, new)
    }

    private fun renameQuery(net: Net, old: String, new: String) {
        val oldKey = Irc.lower(old)
        val newKey = Irc.lower(new)
        val b = net.buffers[oldKey]?.takeIf { it.kind == BufferKind.QUERY } ?: return
        if (oldKey == newKey) {
            b.title = new
            touch(b)
            chatsDirty = true
            return
        }
        if (net.buffers.containsKey(newKey)) {
            add(b, LineKind.NICK, "$old ahora es $new", store = false)
            return
        }
        val from = b.id
        val to = BufferId(net.id, newKey)
        net.buffers.remove(oldKey)
        dirty.remove(b)
        b.flow.value = null
        b.id = to
        b.title = new
        b.flow = flows.getOrPut(to) { MutableStateFlow(null) }
        net.buffers[newKey] = b
        sortTimes[to] = sortTimes.remove(from) ?: 0L
        drafts.remove(from)?.let { drafts[to] = it }
        val waiting = pendingLines.remove(from)
        onDisk {
            val lines = storage.readLines(from, LOAD_LINES) + (waiting ?: emptyList())
            storage.appendLines(to, lines)
            storage.deleteLines(from)
        }
        if (activeId == from) activeId = to
        add(b, LineKind.NICK, "$old ahora es $new", store = false)
        stateChanged()
        chatsDirty = true
        _events.tryEmit(EngineEvent.Renamed(from, to))
    }

    private fun onMode(net: Net, client: IrcClient, msg: IrcMessage, time: Long) {
        val target = msg.param(0)
        if (!client.isChannel(target)) {
            if (me(net, target)) onUserMode(net, msg.param(1), time)
            return
        }
        val b = chan(net, target) ?: return
        val modes = msg.param(1)
        val args = msg.params.drop(2)
        for (ch in Modes.parseChanges(modes, args, net.groups, net.prefix.modes)) {
            val rank = net.prefix.modes.indexOf(ch.mode)
            val arg = ch.arg
            if (rank >= 0 && arg != null) {
                val u = b.users[Irc.lower(arg)] ?: continue
                val symbol = net.prefix.chars.getOrNull(rank) ?: continue
                u.prefix = if (ch.add) sortPrefix(net, u.prefix + symbol) else u.prefix.replace(symbol.toString(), "")
                b.usersDirty = true
            } else if (ch.mode !in net.groups.list) {
                if (ch.add) b.modes[ch.mode] = arg ?: "" else b.modes.remove(ch.mode)
            }
        }
        val setter = msg.nick.ifEmpty { msg.prefix }
        add(b, LineKind.MODE, Modes.describe(setter, modes, args, { me(net, it) }, net.groups, net.prefix.modes), nick = setter, time = time, msgid = msg.msgid)
    }

    private fun onNumeric(net: Net, client: IrcClient, msg: IrcMessage, time: Long) {
        val p = msg.params
        if (regainReply(net, msg)) return
        if (operReply(net, msg, time)) return
        if (listReply(net, client, msg, time)) return
        when (msg.command) {
            // Qué programa es el servidor y qué admite: es para la app, no para leerlo (el 002 ya dice la versión).
            "004" -> Unit
            "005" -> readSupport(net, client)
            // «1 2 :Usuarios locales actuales: 1, máximo: 2»: los números sueltos ya van dentro de la frase.
            "265", "266" -> console(net, msg.last, time = time)
            // UnrealIRCd, al dar el estado de operador: qué avisos del servidor se van a recibir.
            "008" -> console(net, "Avisos del servidor que recibes como operador: ${msg.param(1)}", time = time)
            "221" -> {
                setUmodes(net, msg.param(1).filter { it.isLetter() }, time)
                console(net, "Tus modos de usuario: ${msg.param(1)}", time = time)
            }
            "301" -> {
                val nick = msg.param(1)
                val w = _whois.value
                if (w != null && w.loading && Nicks.same(w.nick, nick)) {
                    _whois.value = w.copy(away = msg.last)
                } else {
                    val b = net.buffers[Irc.lower(nick)]
                    if (b != null && b.lastAway != msg.last) {
                        b.lastAway = msg.last
                        add(b, LineKind.INFO, "$nick está ausente: ${msg.last}", time = time, store = false)
                    }
                }
            }
            "305" -> {
                net.away = false
                netsDirty = true
            }
            "306" -> {
                net.away = true
                netsDirty = true
            }
            "311", "312", "313", "317", "318", "319", "330", "671", "276", "307", "320", "335", "338", "378", "379" -> onWhois(net, msg)
            "321" -> Unit
            "322" -> net.list?.let { list ->
                val name = msg.param(1)
                if (name.isNotEmpty() && name != "*") list.add(ChannelListEntry(name, msg.param(2).toIntOrNull() ?: 0, msg.param(3).replace(LIST_MODES, "")))
                if (list.size % 250 == 0) setList(net, (_lists.value[net.id] ?: ChannelListState()).copy(loading = true, received = list.size))
            }
            "323" -> net.list?.let { list ->
                net.list = null
                net.listJob?.cancel()
                net.listRetried = false
                val sorted = list.sortedWith(compareByDescending<ChannelListEntry> { it.users }.thenBy { it.name.lowercase() })
                setList(net, ChannelListState(loading = false, received = list.size, channels = if (sorted.size > MAX_LIST) sorted.subList(0, MAX_LIST).toList() else sorted, at = clock()))
            }
            "324" -> chan(net, msg.param(1))?.let { b ->
                b.modes.clear()
                for (ch in Modes.parseChanges(msg.param(2), p.drop(3), net.groups, net.prefix.modes)) if (ch.add) b.modes[ch.mode] = ch.arg ?: ""
                touch(b)
            }
            "329", "333", "366", "315", "903" -> if (msg.command == "366") {
                val b = chan(net, msg.param(1))
                val names = b?.names
                if (b != null && names != null) {
                    b.names = null
                    b.users.clear()
                    b.users.putAll(names)
                    b.usersDirty = true
                    touch(b)
                    chatsDirty = true
                }
            }
            "331" -> chan(net, msg.param(1))?.let {
                it.topic = ""
                touch(it)
            }
            "332" -> chan(net, msg.param(1))?.let {
                if (it.topic != msg.param(2)) {
                    it.topic = msg.param(2)
                    touch(it)
                }
            }
            "341" -> info(here(net), "Has invitado a ${msg.param(1)} a ${msg.param(2)}")
            "353" -> {
                val b = chan(net, msg.param(2)) ?: return
                val names = b.names ?: HashMap<String, User>().also { b.names = it }
                val marks = net.prefix.chars
                for (entry in msg.last.split(' ')) {
                    if (entry.isEmpty()) continue
                    var i = 0
                    while (i < entry.length && entry[i] in marks) i++
                    val rest = entry.substring(i)
                    val nick = rest.substringBefore('!')
                    if (nick.isEmpty()) continue
                    val old = b.users[Irc.lower(nick)]
                    names[Irc.lower(nick)] = User(nick, sortPrefix(net, entry.substring(0, i)), old?.away ?: false, rest.substringAfter('!', "").ifEmpty { old?.host ?: "" })
                }
            }
            "401", "402" -> {
                val nick = msg.param(1)
                val w = _whois.value
                if (w != null && w.loading && Nicks.same(w.nick, nick)) {
                    net.whoisJob?.cancel()
                    _whois.value = w.copy(loading = false, found = false)
                } else {
                    val b = net.buffers[Irc.lower(nick)] ?: here(net)
                    add(b, LineKind.ERROR, Numerics.error(msg.command, p)?.first ?: "$nick no está conectado ahora mismo.", time = time, store = false)
                }
            }
            "900" -> console(net, "Has iniciado sesión como ${msg.param(2)}${if (client.saslCurrent == IrcClient.SaslMech.EXTERNAL) " con tu certificado" else ""}.", time = time)
            "902", "904", "905", "906", "908" -> console(net, msg.last, LineKind.ERROR, time)
            else -> {
                val code = msg.command.toIntOrNull() ?: 0
                val view = Numerics.describe(msg, zone)
                if (view == null) {
                    val text = p.drop(1).joinToString(" ")
                    if (code in 400..599) add(here(net), LineKind.ERROR, text, time = time, store = false) else console(net, text, time = time)
                    return
                }
                val named = net.buffers[Irc.lower(if (view.channel.isNotEmpty()) view.channel else msg.param(1))]?.takeIf { it.kind != BufferKind.STATUS }
                val target = when {
                    view.error && named != null -> named
                    view.where == NumericView.Where.STATUS -> net.buffers.getValue(BufferId.STATUS)
                    view.where == NumericView.Where.CHANNEL -> named ?: here(net)
                    else -> here(net)
                }
                add(target, if (view.error) LineKind.ERROR else LineKind.INFO, view.text, time = time, store = false)
                if (view.error && named != null && named.joining) {
                    named.joining = false
                    touch(named)
                    chatsDirty = true
                }
                if (view.error && msg.command == "433") _events.tryEmit(EngineEvent.Message(view.text))
            }
        }
    }

    private fun onWhois(net: Net, msg: IrcMessage) {
        val nick = msg.param(1)
        val w = _whois.value
        if (w == null || !Nicks.same(w.nick, nick)) {
            Numerics.describe(msg, zone)?.let { console(net, it.text) }
            return
        }
        _whois.value = when (msg.command) {
            "311" -> w.copy(nick = nick, user = msg.param(2), host = msg.param(3), realname = msg.last, found = true)
            "312" -> w.copy(server = msg.param(2))
            "313" -> w.copy(oper = true)
            "317" -> w.copy(idleSeconds = msg.param(2).toLongOrNull() ?: -1, signon = (msg.param(3).toLongOrNull() ?: 0) * 1000)
            "319" -> w.copy(channels = w.channels + msg.last.trim().split(' ').filter { it.isNotEmpty() })
            "330" -> w.copy(account = msg.param(2))
            "671" -> w.copy(secure = true)
            "318" -> {
                net.whoisJob?.cancel()
                w.copy(loading = false, found = w.user.isNotEmpty())
            }
            else -> w
        }
    }

    // ───────────────────────── Lo que escribe el usuario ─────────────────────────

    private fun say(b: Buf, text: String, action: Boolean = false) {
        val net = b.net
        val c = net.client
        if (c == null || !c.registered) {
            error(b, "No hay conexión con ${net.config.name}: no se ha enviado.")
            return
        }
        if (b.kind == BufferKind.STATUS) {
            c.send(text)
            add(b, LineKind.SERVER, "→ " + hideSecrets(text))
            return
        }
        val echo = c.has("echo-message")
        val mine = if (b.kind == BufferKind.CHANNEL) b.users[Irc.lower(net.nick)]?.prefix?.take(1) ?: "" else ""
        for (part in Text.split(text, maxOf(100, 400 - Text.bytes(b.title)))) {
            c.send(Irc.format("PRIVMSG", listOf(b.title, if (action) "\u0001ACTION $part\u0001" else part)))
            val line = add(b, if (action) LineKind.ACTION else LineKind.MSG, part, nick = net.nick, prefix = mine, self = true, store = !echo) ?: continue
            if (echo) b.pending.add(line.id)
            if (b.kind == BufferKind.CHANNEL) b.talkers[Irc.lower(net.nick)] = line.time
        }
        if (c.silence() > 30_000) c.nudge(15_000)
    }

    /** Una orden escrita tal cual en la consola, sin las contraseñas que lleve: lo que se ve queda en pantalla. */
    private fun hideSecrets(line: String): String {
        val words = line.trim().split(SPACES)
        return when (words[0].uppercase()) {
            "OPER" -> if (words.size > 2) "${words[0]} ${words[1]} ••••" else line
            "PASS" -> if (words.size > 1) "${words[0]} ••••" else line
            else -> line
        }
    }

    private fun command(b: Buf, input: String) {
        val net = b.net
        val name = input.substringBefore(' ').lowercase()
        val args = input.substringAfter(' ', "").trim()
        val words = if (args.isEmpty()) emptyList() else args.split(SPACES)
        val rest = if (words.size > 1) args.substring(words[0].length).trim() else ""
        val inChannel = b.kind == BufferKind.CHANNEL
        val c = net.client?.takeIf { it.registered }

        fun usage(text: String) {
            error(b, "Así se usa: $text")
        }

        fun server(line: String) {
            if (c == null) error(b, "No hay conexión con ${net.config.name}.") else c.send(line)
        }

        fun onlyChannel(): Boolean {
            if (!inChannel) error(b, "Eso solo se puede hacer dentro de un canal.")
            return inChannel
        }

        when (name) {
            "me" -> if (args.isEmpty()) usage("/me texto") else say(b, args, action = true)
            "say" -> if (args.isNotEmpty()) say(b, args)
            "join", "j" -> if (words.isEmpty()) usage("/join #canal") else joinChannel(net, words[0], words.getOrElse(1) { "" }, open = true)
            "part", "leave", "close" -> {
                val first = words.firstOrNull()
                if (first != null && isChannelName(net, first)) chan(net, first)?.let { closeBuf(it, rest) }
                else if (b.kind != BufferKind.STATUS) closeBuf(b, args)
            }
            "msg", "m" -> if (words.size < 2) usage("/msg apodo texto") else {
                val target = if (isChannelName(net, words[0])) chan(net, words[0]) else query(net, words[0])
                if (target != null) say(target, rest) else server(Irc.format("PRIVMSG", listOf(words[0], rest)))
            }
            "query", "q" -> if (words.isEmpty()) usage("/query apodo") else {
                val target = query(net, words[0])
                if (rest.isNotEmpty()) say(target, rest)
                _events.tryEmit(EngineEvent.OpenChat(target.id))
            }
            "notice" -> if (words.size < 2) usage("/notice apodo texto") else {
                server(Irc.format("NOTICE", listOf(words[0], rest)))
                if (c != null) add(b, LineKind.NOTICE, rest, nick = net.nick, self = true, store = false)
            }
            "nick" -> if (words.isEmpty()) usage("/nick apodo") else {
                // Pedir otro apodo a mano manda sobre el que el motor estuviera esperando recuperar.
                if (!Nicks.same(words[0], net.regain)) wantNick(net, "")
                server(Irc.format("NICK", listOf(words[0])))
            }
            "away" -> server(Irc.format("AWAY", listOf(args.ifEmpty { settings.awayMessage.ifBlank { "Ausente" } })))
            "back" -> server("AWAY")
            "whois", "w" -> {
                val nick = words.firstOrNull() ?: b.title.takeIf { b.kind == BufferKind.QUERY }
                if (nick == null) usage("/whois apodo") else {
                    askWhois(net, nick)
                    _events.tryEmit(EngineEvent.ShowWhois(net.id, nick))
                }
            }
            "topic" -> if (onlyChannel()) server(if (args.isEmpty()) "TOPIC ${b.title}" else Irc.format("TOPIC", listOf(b.title, args)))
            "op", "deop", "voice", "devoice" -> if (onlyChannel()) {
                if (words.isEmpty()) usage("/$name apodo")
                else mode(b, when (name) { "op" -> "+o"; "deop" -> "-o"; "voice" -> "+v"; else -> "-v" }, words)
            }
            "kick" -> if (onlyChannel()) {
                if (words.isEmpty()) usage("/kick apodo [motivo]") else server(Irc.format("KICK", if (rest.isEmpty()) listOf(b.title, words[0]) else listOf(b.title, words[0], rest)))
            }
            "ban" -> if (onlyChannel()) {
                if (words.isEmpty()) server("MODE ${b.title} +b")
                else mode(b, "+b", listOf(if (Modes.isMask(words[0])) words[0] else Modes.banMask(words[0], b.users[Irc.lower(words[0])]?.host?.ifEmpty { null })))
            }
            "unban" -> if (onlyChannel()) {
                if (words.isEmpty()) usage("/unban máscara")
                else mode(b, "-b", listOf(if (Modes.isMask(words[0])) words[0] else Modes.banMask(words[0], b.users[Irc.lower(words[0])]?.host?.ifEmpty { null })))
            }
            "kickban", "kb" -> if (onlyChannel()) {
                if (words.isEmpty()) usage("/kickban apodo [motivo]") else {
                    mode(b, "+b", listOf(Modes.banMask(words[0], b.users[Irc.lower(words[0])]?.host?.ifEmpty { null })))
                    server(Irc.format("KICK", if (rest.isEmpty()) listOf(b.title, words[0]) else listOf(b.title, words[0], rest)))
                }
            }
            "invite" -> if (words.isEmpty()) usage("/invite apodo [#canal]") else {
                val channel = words.getOrNull(1) ?: b.title.takeIf { inChannel }
                if (channel == null) usage("/invite apodo #canal") else server("INVITE ${words[0]} $channel")
            }
            "ignore" -> if (words.isEmpty()) {
                info(b, if (settings.ignore.isEmpty()) "No ignoras a nadie." else "Ignoras a: " + settings.ignore.joinToString(", "))
            } else {
                setIgnored(words[0], true)
                info(b, "Ya no verás los mensajes de ${words[0]}.")
            }
            "unignore" -> if (words.isEmpty()) usage("/unignore apodo") else {
                setIgnored(words[0], false)
                info(b, "Vuelves a ver los mensajes de ${words[0]}.")
            }
            "mode" -> if (words.isEmpty()) {
                if (inChannel) server("MODE ${b.title}") else usage("/mode #canal +modos")
            } else if (inChannel && (words[0].startsWith("+") || words[0].startsWith("-"))) {
                server("MODE ${b.title} $args")
            } else {
                server("MODE $args")
            }
            "list" -> {
                askList(net)
                info(b, "Pidiendo la lista de canales: la verás en «Explorar».")
            }
            "oper" -> askOper(b, words, rest)
            "quit", "disconnect" -> turnOff(net, args.ifEmpty { settings.quitMessage })
            "raw", "quote" -> if (args.isEmpty()) usage("/raw ORDEN parámetros") else server(args)
            else -> server(if (args.isEmpty()) name.uppercase() else "${name.uppercase()} $args")
        }
    }

    companion object {
        internal const val CONFIG = "config.json"
        internal const val STATE = "estado.json"
        const val TALKER_WINDOW = 10 * 60_000L
        const val MAX_LINES = 1500
        const val KEEP_LINES = 1200
        const val CONSOLE_LINES = 500
        const val LOAD_LINES = 300
        const val MAX_LIST = 5000
        const val HISTORY_FIRST = 100
        const val REPEAT_SCAN = 500
        const val HISTORY_CATCHUP = 200
        const val TICK = 30_000L

        /** Veces que se intenta coger el apodo pendiente en una misma conexión. */
        const val REGAIN_TRIES = 6

        /** Comprobaciones seguidas (una por [TICK]) antes de pasar a mirar solo una de cada [REGAIN_SLOW]. */
        const val REGAIN_EAGER = 12
        const val REGAIN_SLOW = 10
        const val STATE_DELAY = 2_000L
        const val LINES_DELAY = 1_000L
        const val WHOIS_TIMEOUT = 10_000L
        const val LIST_TIMEOUT = 20_000L

        /** Lo más que se espera (en segundos) a que un servidor deje pedir la lista de canales a quien acaba de llegar. */
        const val LIST_WAIT_MAX = 600
        private val NUMBER = Regex("\\d+")
        const val NUDGE_GRACE = 8_000L
        const val LOST_GRACE = 4_000L
        const val WAITING_NETWORK = "Esperando a que vuelva la conexión a internet."

        /** Espera tras entrar en una red antes de pedir el estado de operador. */
        const val OPER_DELAY = 1_000L

        /** Margen para atribuir una respuesta del servidor al último OPER enviado. */
        const val OPER_REPLY_WINDOW = 30_000L

        /** Lo que se espera esa respuesta. UnrealIRCd contesta al momento, pero retrasa a quien acaba de fallar otro. */
        const val OPER_SILENCE = 15_000L
        const val OPER_GRANTED = "Ya eres operador de esta red."
        const val OPER_GONE = "Ya no eres operador de esta red."
        const val OPER_DENIED = "El servidor no te ha dado el estado de operador"

        /** Esperas entre reintentos de conexión (ms): rápido al principio, cada cinco minutos como mucho. */
        val RETRY_DELAYS = longArrayOf(2_000, 5_000, 10_000, 20_000, 40_000, 80_000, 120_000, 180_000, 300_000)
        private val SPACES = Regex("\\s+")
        private val LIST_MODES = Regex("^\\[\\+[^\\]]*] ?")
    }
}
