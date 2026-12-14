package es.rogertp.onda.core.irc

import es.rogertp.onda.core.model.NetworkConfig
import es.rogertp.onda.core.net.ClientIdentity
import es.rogertp.onda.core.net.Transport
import es.rogertp.onda.core.net.TransportFactory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.Base64
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.random.Random

/**
 * Una conexión con un servidor IRC: abre el canal, se registra (capacidades, cuenta, apodo), mantiene viva
 * la conexión y entrega cada mensaje recibido. Sirve para un solo intento; para reconectar se crea otra.
 *
 * Todo lo que no sea leer o escribir del canal ocurre en el hilo de [scope] (el del motor), así que quien la
 * usa no necesita cerrojos.
 */
class IrcClient(
    val network: NetworkConfig,
    wantedNick: String,
    private val username: String,
    private val realname: String,
    private val transports: TransportFactory,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val listener: Listener,
    private val mono: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Apodo de repuesto: lo primero que se prueba si [wantedNick] está ocupado. */
    altNick: String = "",
    /** Certificado de cliente que se presenta al servidor. Solo se usa si la conexión es cifrada. */
    identity: ClientIdentity? = null,
) {
    /** Formas de iniciar sesión en la cuenta mientras se conecta. */
    enum class SaslMech { EXTERNAL, PLAIN }

    interface Listener {
        /** El servidor nos ha aceptado: ya hay apodo definitivo. */
        fun onRegistered(client: IrcClient) {}

        /** Ha terminado el saludo del servidor: buen momento para entrar en los canales. */
        fun onReady(client: IrcClient) {}

        fun onMessage(client: IrcClient, msg: IrcMessage) {}

        /** Se ha procesado todo lo recibido de una vez: momento de publicar los cambios. */
        fun onBatch(client: IrcClient) {}

        /** La conexión ha terminado. [error] indica que no fue a petición nuestra. */
        fun onClosed(client: IrcClient, reason: String, error: Boolean) {}
    }

    var nick: String = wantedNick
        private set
    var registered = false
        private set
    var ready = false
        private set
    var closed = false
        private set

    /** Retardo medido con el servidor (ms), o -1. */
    var lagMs = -1
        private set

    /** Cuenta con la que se ha iniciado sesión, si la hay. */
    var account = ""
        private set

    /** El inicio de sesión con la cuenta ha fallado (la conexión sigue, sin identificar). */
    var saslFailed = false
        private set

    /** Con qué se ha iniciado sesión al conectar; null si no se ha hecho. */
    var saslDone: SaslMech? = null
        private set

    /** Lo que se ha probado sin éxito para iniciar sesión, por orden. */
    val saslRejected: List<SaslMech> get() = rejected

    /** La red pide iniciar sesión con el certificado y hay uno que presentar. */
    val wantsExternal: Boolean get() = network.saslExternal && identity != null

    /**
     * Se quería iniciar sesión con el certificado y no se ha llegado a probar: el servidor no lo ofrece (o no
     * tiene cuentas). Solo tiene sentido mirarlo una vez dentro.
     */
    val externalUnsupported: Boolean get() = wantsExternal && !externalPlanned

    /** El servidor ofrece iniciar sesión al conectar (SASL), sea de la forma que sea. Solo tiene sentido mirarlo una vez dentro. */
    val saslOffered: Boolean get() = "sasl" in available

    /** El apodo pedido estaba ocupado al conectar y se ha entrado con otro. */
    var collided = false
        private set

    val caps: MutableSet<String> = HashSet()
    val isupport: MutableMap<String, String> = HashMap()

    /** El apodo con el que se quería entrar. */
    val wanted: String = wantedNick
    private val firstNick = wantedNick
    private val spareNick = altNick.takeIf { it.isNotEmpty() && Irc.lower(it) != Irc.lower(wantedNick) }
    private var spareTried = false
    private var transport: Transport? = null
    private var job: Job? = null
    private var writerJob: Job? = null
    private val urgent = Channel<String>(Channel.UNLIMITED)
    private val queue = Channel<String>(Channel.UNLIMITED)
    private val background = Channel<String>(Channel.UNLIMITED)

    /** A qué ritmo se puede escribir a este servidor sin que lo tome por una inundación. */
    @Volatile
    var pace: Pace = Pace.NORMAL
        private set

    private val available = HashMap<String, String>()
    private var capRequested = false
    private var capEnded = false
    private var saslInProgress = false
    private val identity: ClientIdentity? = identity?.takeIf { network.tls }
    private val saslQueue = ArrayDeque<SaslMech>()
    private val rejected = ArrayList<SaslMech>()
    private var saslTrying: SaslMech? = null

    /** El servidor ya ha dicho que no a un intento de iniciar sesión, y puede repetirlo al terminar de entrar. */
    private var saslRefused = false
    private var externalPlanned = false

    /** La forma de iniciar sesión que se está probando ahora mismo. */
    val saslCurrent: SaslMech? get() = saslTrying
    private var nickTries = 0
    private var serverError = ""
    private var quitting = false
    private var startedAt = 0L
    private var lastRx = 0L
    private var pingSentAt = 0L

    val hasSaslLogin: Boolean get() = network.saslAccount.isNotEmpty() && network.saslPassword.isNotEmpty()

    fun has(cap: String): Boolean = cap in caps

    val chanTypes: String get() = isupport["CHANTYPES"]?.ifEmpty { null } ?: "#&"

    fun isChannel(name: String): Boolean = name.isNotEmpty() && name[0] in chanTypes

    fun start() {
        startedAt = mono()
        lastRx = startedAt
        job = scope.launch {
            val t = try {
                withContext(io) { transports.open(network.host, network.port, network.tls, network.allowInvalidCert, CONNECT_TIMEOUT, identity) }
            } catch (e: Exception) {
                finish(describe(e, network), true)
                return@launch
            }
            if (closed) {
                runCatching { t.close() }
                return@launch
            }
            transport = t
            writerJob = scope.launch(io) { writeLoop(t) }
            register()
            scope.launch {
                delay(REGISTER_TIMEOUT)
                if (!registered && !closed) finish("El servidor no ha respondido a tiempo.", true)
            }
            readLoop(t)
        }
    }

    /** Envía una línea respetando el límite de velocidad del servidor. */
    fun send(line: String) {
        if (!closed) queue.trySend(Irc.oneLine(line))
    }

    /** Envía una línea cuando no haya nada más importante esperando (consultas que la app hace por su cuenta). */
    fun sendLater(line: String) {
        if (!closed) background.trySend(Irc.oneLine(line))
    }

    /** Envía una línea cuanto antes (registro, respuestas a PING). */
    fun sendNow(line: String) {
        if (!closed) urgent.trySend(Irc.oneLine(line))
    }

    /** Despedirse y cerrar. */
    fun quit(message: String) {
        if (closed) return
        if (transport == null) {
            finish("", false)
            return
        }
        quitting = true
        sendNow(Irc.format("QUIT", listOf(message)))
        scope.launch {
            delay(1500)
            finish("", false)
        }
    }

    fun close(reason: String = "", error: Boolean = false) = finish(reason, error)

    /** Comprobación periódica (la llama el motor): pregunta al servidor si lleva mucho callado. */
    fun tick() {
        if (closed || !registered) return
        if (pingSentAt == 0L && mono() - lastRx >= IDLE_PING) ping(PING_GRACE)
    }

    /** Comprueba ya si la conexión sigue viva (ha cambiado la red del móvil, o se quiere enviar tras un rato callados). */
    fun nudge(graceMs: Long = 10_000) {
        if (closed || !registered || pingSentAt != 0L) return
        ping(graceMs)
    }

    /** Milisegundos desde que se recibió algo del servidor. */
    fun silence(): Long = mono() - lastRx

    private fun ping(graceMs: Long) {
        val sent = mono()
        pingSentAt = sent
        sendNow("PING :lag$sent")
        scope.launch {
            delay(graceMs)
            if (!closed && pingSentAt == sent && lastRx <= sent) finish("Se ha perdido la conexión con el servidor.", true)
        }
    }

    private fun register() {
        sendNow("CAP LS 302")
        if (network.password.isNotEmpty()) sendNow(Irc.format("PASS", listOf(network.password)))
        sendNow(Irc.format("NICK", listOf(nick)))
        sendNow(Irc.format("USER", listOf(username.ifEmpty { "onda" }, "0", "*", realname.ifEmpty { nick })))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun writeLoop(t: Transport) {
        // Se lleva la misma cuenta que los servidores: cada línea deja una «deuda» de tiempo que se va pagando
        // sola, y no se escribe si con ella la deuda pasaría del tope. Así el servidor nunca tiene texto nuestro
        // sin atender, que es por lo que expulsa («Excess Flood»).
        var debt = 0L
        var last = mono()
        var freeHistory = 0

        fun write(line: String) {
            t.output.write((line + "\r\n").toByteArray(Charsets.UTF_8))
            t.output.flush()
        }
        try {
            while (true) {
                // Por orden: lo urgente, lo que pide la persona y, si no hay nada más, lo que la app hace por su cuenta.
                var metered = true
                val line: String = select {
                    urgent.onReceive {
                        metered = false
                        it
                    }
                    queue.onReceive { it }
                    background.onReceive { it }
                }
                val p = pace
                if (metered && freeHistory < p.freeHistory && line.startsWith("CHATHISTORY ")) {
                    freeHistory++
                    metered = false
                }
                if (metered) {
                    val cost = p.cost(line)
                    while (true) {
                        val now = mono()
                        debt = maxOf(0L, debt - (now - last))
                        last = now
                        // (Una línea que por sí sola pasa del tope sale en cuanto no queda nada pendiente.)
                        val wait = minOf(debt, debt + cost - p.limit)
                        if (wait <= 0) break
                        // Mientras se espera, lo urgente (contestar a un PING) sigue saliendo. Con «select»,
                        // o se recoge la línea o vence la espera: nunca se pierde una por coincidir las dos cosas.
                        select<String?> {
                            urgent.onReceive { it }
                            onTimeout(wait) { null }
                        }?.let { write(it) }
                    }
                    debt += cost
                }
                write(line)
            }
        } catch (_: ClosedReceiveChannelException) {
        } catch (e: IOException) {
            scope.launch { finish(if (quitting) "" else describe(e, network), !quitting) }
        }
    }

    private suspend fun readLoop(t: Transport) {
        val chunk = ByteArray(8192)
        var line = ByteArray(1024)
        var len = 0
        var skipping = false
        var reason: String
        try {
            while (true) {
                val n = withContext(io) { t.input.read(chunk) }
                if (n < 0) {
                    reason = "El servidor ha cerrado la conexión."
                    break
                }
                if (closed) return
                lastRx = mono()
                for (i in 0 until n) {
                    val b = chunk[i]
                    if (b == '\n'.code.toByte()) {
                        if (!skipping) {
                            val end = if (len > 0 && line[len - 1] == '\r'.code.toByte()) len - 1 else len
                            if (end > 0) handle(LineDecoder.decode(line, 0, end))
                        }
                        len = 0
                        skipping = false
                    } else if (!skipping) {
                        if (len == line.size) {
                            if (len >= MAX_LINE) {
                                skipping = true
                                continue
                            }
                            line = line.copyOf(len * 2)
                        }
                        line[len++] = b
                    }
                    if (closed) return
                }
                listener.onBatch(this)
            }
        } catch (e: IOException) {
            reason = describe(e, network)
        }
        if (closed) return
        when {
            quitting -> finish("", false)
            serverError.isNotEmpty() -> finish("El servidor ha cerrado la conexión: $serverError", true)
            else -> finish(reason, true)
        }
    }

    private fun finish(reason: String, error: Boolean) {
        if (closed) return
        closed = true
        urgent.close()
        queue.close()
        background.close()
        val t = transport
        transport = null
        if (t != null) scope.launch(io) { runCatching { t.close() } }
        writerJob?.cancel()
        listener.onClosed(this, reason, error)
        listener.onBatch(this)
        job?.cancel()
    }

    private fun handle(text: String) {
        val msg = Irc.parse(text) ?: return
        when (msg.command) {
            "PING" -> {
                sendNow(Irc.format("PONG", listOf(msg.last)))
                return
            }
            "PONG" -> {
                val token = msg.last
                if (token.startsWith("lag")) {
                    token.substring(3).toLongOrNull()?.let { sent ->
                        lagMs = (mono() - sent).coerceIn(0, 600_000).toInt()
                        if (pingSentAt == sent) pingSentAt = 0
                    }
                    return
                }
            }
            "CAP" -> {
                handleCap(msg)
                return
            }
            "AUTHENTICATE" -> {
                if (msg.param(0) == "+") sendSaslPayload()
                return
            }
            "900" -> account = msg.param(2)
            "903" -> {
                if (saslInProgress) saslDone = saslTrying
                saslRefused = false
                endSasl()
            }
            "907" -> endSasl()
            "902", "904", "905", "906" -> {
                // UnrealIRCd, tras decir que no (904), da el intento por cancelado (906) al terminar de entrar: es el
                // mismo fallo, que ya está contado, y no otro.
                if (msg.command == "906" && !saslInProgress && saslRefused) {
                    saslRefused = false
                    return
                }
                if (saslInProgress) {
                    saslTrying?.let { rejected += it }
                    // Si queda otra forma de entrar (la contraseña, tras no valer el certificado), se prueba antes
                    // de rendirse; y de este rechazo no se dice nada, que no es el resultado.
                    if (!registered && saslQueue.isNotEmpty()) {
                        nextSasl()
                        return
                    }
                    saslRefused = msg.command != "906"
                }
                saslFailed = true
                endSasl()
            }
            "001" -> {
                registered = true
                if (msg.param(0).isNotEmpty()) nick = msg.param(0)
                listener.onRegistered(this)
                scope.launch {
                    delay(READY_FALLBACK)
                    markReady()
                }
            }
            "004" -> pace = Pace.of(msg.param(2))
            "005" -> {
                for (i in 1 until msg.params.size - 1) {
                    val token = msg.params[i]
                    if (token.startsWith("-")) isupport.remove(token.substring(1))
                    else isupport[token.substringBefore('=')] = token.substringAfter('=', "")
                }
            }
            "376", "422" -> markReady()
            "433", "436", "437" -> if (!registered) {
                collided = true
                if (spareNick != null && !spareTried) {
                    spareTried = true
                    nick = spareNick
                } else {
                    nickTries++
                    nick = alternative(nickTries)
                }
                sendNow(Irc.format("NICK", listOf(nick)))
            }
            "432" -> if (!registered) {
                if (nickTries >= 100) {
                    finish("El servidor no acepta el apodo «$firstNick».", true)
                    return
                }
                if (spareNick != null && !spareTried) {
                    // El servidor no admite el apodo tal cual (símbolos, longitud…): antes que uno inventado, el de repuesto.
                    spareTried = true
                    nick = spareNick
                } else {
                    nickTries = 100
                    nick = "Onda" + Random.nextInt(1000, 9999)
                }
                sendNow(Irc.format("NICK", listOf(nick)))
            }
            "NICK" -> if (Irc.lower(msg.nick) == Irc.lower(nick) && msg.param(0).isNotEmpty()) nick = msg.param(0)
            "ERROR" -> serverError = msg.last
        }
        if (pingSentAt != 0L && lastRx > pingSentAt) pingSentAt = 0
        listener.onMessage(this, msg)
    }

    private fun markReady() {
        if (ready || closed || !registered) return
        ready = true
        listener.onReady(this)
        listener.onBatch(this)
    }

    private fun alternative(tries: Int): String = when {
        tries <= 3 && firstNick.length + tries <= 30 -> firstNick + "_".repeat(tries)
        else -> firstNick.take(8) + Random.nextInt(100, 999)
    }

    private fun handleCap(msg: IrcMessage) {
        when (msg.param(1).uppercase()) {
            "LS" -> {
                val more = msg.params.size > 3 && msg.param(2) == "*"
                readCaps(msg.last)
                if (!more && !capRequested) requestCaps()
            }
            "NEW" -> {
                readCaps(msg.last)
                val fresh = WANTED_CAPS.filter { it in available && it !in caps }
                if (fresh.isNotEmpty()) sendNow("CAP REQ :" + fresh.joinToString(" "))
            }
            "DEL" -> for (c in msg.last.split(' ')) {
                caps.remove(c)
                available.remove(c)
            }
            "ACK" -> {
                for (c in msg.last.split(' ')) {
                    if (c.startsWith("-")) caps.remove(c.substring(1)) else if (c.isNotEmpty()) caps.add(c.substringBefore('='))
                }
                if (!registered && !capEnded && !saslInProgress) {
                    if ("sasl" in caps && saslQueue.isNotEmpty()) startSasl() else endCaps()
                }
            }
            "NAK" -> if (!registered && !saslInProgress) {
                saslQueue.clear()
                externalPlanned = false
                endCaps()
            }
        }
    }

    private fun readCaps(list: String) {
        for (c in list.split(' ')) if (c.isNotEmpty()) available[c.substringBefore('=')] = c.substringAfter('=', "")
    }

    private fun requestCaps() {
        capRequested = true
        val wanted = WANTED_CAPS.filter { it in available }.toMutableList()
        saslQueue.clear()
        saslQueue.addAll(saslPlan())
        externalPlanned = SaslMech.EXTERNAL in saslQueue
        if (saslQueue.isNotEmpty()) wanted += "sasl"
        if (wanted.isEmpty()) endCaps() else sendNow("CAP REQ :" + wanted.joinToString(" "))
    }

    /** Las formas de iniciar sesión que se van a probar, por orden: lo configurado que el servidor diga admitir. */
    private fun saslPlan(): List<SaslMech> {
        // El servidor dice cuáles admite («sasl=PLAIN,EXTERNAL»); si no lo dice, se prueba sin más.
        val offered = (available["sasl"] ?: return emptyList()).split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }
        val plan = ArrayList<SaslMech>()
        if (wantsExternal && (offered.isEmpty() || "EXTERNAL" in offered)) plan += SaslMech.EXTERNAL
        if (hasSaslLogin && (offered.isEmpty() || "PLAIN" in offered)) plan += SaslMech.PLAIN
        return plan
    }

    private fun endCaps() {
        if (capEnded) return
        capEnded = true
        if (!registered) sendNow("CAP END")
    }

    private fun startSasl() {
        saslInProgress = true
        nextSasl()
        scope.launch {
            delay(SASL_TIMEOUT)
            if (saslInProgress && !closed) {
                saslTrying?.let { rejected += it }
                saslFailed = true
                // Se entra sin esperar más: el servidor dará el intento por cancelado, y eso ya está contado.
                saslRefused = true
                endSasl()
            }
        }
    }

    private fun nextSasl() {
        val mech = saslQueue.removeFirst()
        saslTrying = mech
        sendNow("AUTHENTICATE " + mech.name)
    }

    private fun sendSaslPayload() {
        if (!saslInProgress) return
        if (saslTrying == SaslMech.EXTERNAL) {
            // Con el certificado no hay nada que decir: quién eres ya lo sabe el servidor por la conexión.
            sendNow("AUTHENTICATE +")
            return
        }
        val raw = "${network.saslAccount}\u0000${network.saslAccount}\u0000${network.saslPassword}".toByteArray(Charsets.UTF_8)
        val encoded = Base64.getEncoder().encodeToString(raw)
        var i = 0
        while (i < encoded.length) {
            val end = minOf(encoded.length, i + 400)
            sendNow("AUTHENTICATE " + encoded.substring(i, end))
            i = end
        }
        if (encoded.length % 400 == 0) sendNow("AUTHENTICATE +")
    }

    private fun endSasl() {
        if (!saslInProgress) return
        saslInProgress = false
        saslTrying = null
        saslQueue.clear()
        endCaps()
    }

    companion object {
        val WANTED_CAPS = listOf(
            "server-time", "message-tags", "multi-prefix", "away-notify", "account-notify", "extended-join", "chghost", "batch",
            "echo-message", "cap-notify", "userhost-in-names", "account-tag", "setname", "invite-notify", "draft/chathistory", "chathistory",
            // Sin esto, Ergo cuenta las entradas y salidas antiguas como mensajes en inglés de un tal «HistServ».
            "draft/event-playback",
        )
        const val CONNECT_TIMEOUT = 15_000
        const val REGISTER_TIMEOUT = 45_000L
        const val SASL_TIMEOUT = 20_000L
        const val READY_FALLBACK = 4_000L

        /** Si el servidor lleva este tiempo callado, se le pregunta si sigue ahí. */
        const val IDLE_PING = 120_000L
        const val PING_GRACE = 45_000L

        const val MAX_LINE = 16 * 1024

        /** Explica un fallo de conexión en castellano llano. */
        fun describe(e: Throwable, network: NetworkConfig): String {
            val message = e.message ?: ""
            return when {
                e is UnknownHostException -> "No se encuentra el servidor «${network.host}». Revisa la dirección o tu conexión a internet."
                e is SocketTimeoutException -> "El servidor no responde."
                e is NoRouteToHostException || message.contains("unreachable", ignoreCase = true) -> "No hay conexión a internet."
                e is ConnectException -> "El servidor no acepta conexiones en el puerto ${network.port}."
                e is SSLPeerUnverifiedException || e.cause is CertificateException || (e is SSLHandshakeException && message.contains("ertificat")) || message.contains("Trust anchor") ->
                    "El certificado de seguridad del servidor no es válido."
                e is SSLException && (message.contains("plaintext", ignoreCase = true) || message.contains("Unrecognized SSL", ignoreCase = true) || message.contains("record", ignoreCase = true) || message.contains("WRONG_VERSION", ignoreCase = true)) ->
                    "Ese puerto no admite conexión cifrada. Prueba con el 6697 o desactiva el cifrado."
                e is SSLException -> "No se ha podido establecer la conexión cifrada."
                else -> "Se ha cortado la conexión."
            }
        }
    }
}
