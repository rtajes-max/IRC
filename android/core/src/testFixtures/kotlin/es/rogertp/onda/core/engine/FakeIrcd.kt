package es.rogertp.onda.core.engine

import es.rogertp.onda.core.cert.Certs
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/**
 * Un servidor IRC de mentira para las pruebas: escucha en un puerto local y contesta lo imprescindible
 * (registro, capacidades, cuenta, canales, eco de mensajes, historial, lista de canales, WHOIS, operadores).
 *
 * Con [tls], la conexión va cifrada (con un certificado de usar y tirar) y el servidor pide al cliente el suyo,
 * como hacen los servidores de IRC: así se prueban los operadores y las cuentas que se reconocen por certificado.
 */
class FakeIrcd(
    private val caps: String = "server-time message-tags multi-prefix batch echo-message draft/chathistory draft/event-playback sasl=PLAIN",
    tls: Boolean = false,
) : Closeable {
    /** Un operador dado de alta en el servidor: se le reconoce por la huella de su certificado, por contraseña o por las dos cosas. */
    class Oper(val certfp: String? = null, val password: String? = null, val auto: Boolean = false)

    private val server: ServerSocket = if (tls) secureServer() else ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort

    /** Operadores del servidor, por nombre. */
    val opers = ConcurrentHashMap<String, Oper>()

    /**
     * Contesta a OPER como UnrealIRCd (cambio de modo, aviso 008 y 381; 464 si no vale la contraseña o el
     * certificado). Si no, como Ergo (381 y luego el modo; 491 para cualquier rechazo).
     */
    @Volatile
    var unreal = false

    /**
     * Si no es null, el servidor contesta a OPER solo con este aviso, sin número de error (como UnrealIRCd cuando
     * la clase de operador está mal puesta o exige otra conexión). Vacío: no contesta nada.
     */
    @Volatile
    var operNotice: String? = null

    /** Cuentas que se reconocen por certificado (SASL EXTERNAL): huella → cuenta. */
    val certAccounts = ConcurrentHashMap<String, String>()

    /** El servidor acepta (o no) la contraseña de la cuenta (SASL PLAIN). */
    @Volatile
    var plainOk = true
    val sessions = CopyOnWriteArrayList<Session>()

    /** Conexiones aceptadas desde que arrancó (las sesiones cerradas salen de [sessions]; esta cuenta no baja). */
    val accepted = java.util.concurrent.atomic.AtomicInteger()

    /** Todo lo recibido de los clientes, para comprobarlo. */
    val received = LinkedBlockingQueue<String>()

    /** Apodos que el servidor da por ocupados. */
    val taken = CopyOnWriteArrayList<String>()

    /** Lo que el servidor devuelve como historial de cada canal o persona: pares (quién, texto, hora). */
    val history = HashMap<String, List<Triple<String, String, Long>>>()

    /** Sucesos antiguos (entradas, salidas, tema…) que van dentro del historial: hora y la línea tal cual, sin etiquetas. */
    val pastEvents = HashMap<String, List<Pair<Long, String>>>()

    /** Canales de la lista de canales: nombre, gente, tema. */
    var channels = listOf(Triple("#general", 12, "Canal general"), Triple("#musica", 30, "[+nt] Música"), Triple("#vacio", 1, ""))

    /**
     * Segundos que hay que llevar conectado para que el servidor dé la lista de canales, como UnrealIRCd tal como
     * viene: antes contesta 421 («orden desconocida») con el motivo. 0: la da siempre.
     */
    @Volatile
    var listAfter = 0

    /** Si no es null, el servidor se niega siempre a dar la lista con esta respuesta: número y resto («263 LIST :…»). */
    @Volatile
    var listRefusal: String? = null

    /** Si devuelve true, el servidor no hace nada más con esa línea. */
    @Volatile
    var intercept: (Session, String) -> Boolean = { _, _ -> false }

    /** Con qué programa dice el servidor que funciona (de eso depende el ritmo al que le escribe la app). */
    @Volatile
    var version = "ergo-pruebas"

    /** El servidor deja de contestar a los PING (para probar la detección de conexión muerta). */
    @Volatile
    var deaf = false

    @Volatile
    var saslPayload = ""
    private var msgSeq = 0

    inner class Session(private val socket: Socket) {
        /** Cuándo se abrió la conexión. */
        val since = System.currentTimeMillis()
        var nick = "*"
        var user = false
        var welcomed = false
        var negotiating = false

        /** Se ha empezado a iniciar sesión y no se ha conseguido (todavía). */
        var saslOpen = false

        /** Huella (SHA-256) del certificado con el que se ha presentado el cliente; null si no ha presentado ninguno. */
        @Volatile
        var certfp: String? = null

        @Volatile
        var oper = false
        private var mech = ""
        val acked = HashSet<String>()
        val joined = CopyOnWriteArrayList<String>()
        private val out = socket.getOutputStream()

        @Synchronized
        fun send(line: String) {
            try {
                out.write((line + "\r\n").toByteArray(Charsets.UTF_8))
                out.flush()
            } catch (_: Exception) {
            }
        }

        fun num(code: String, rest: String) = send(":irc.prueba $code $nick $rest")

        fun close() {
            runCatching { socket.close() }
        }

        val mask: String get() = "$nick!u@host"

        fun run() {
            try {
                (socket as? SSLSocket)?.let { secure ->
                    secure.startHandshake()
                    certfp = runCatching { secure.session.peerCertificates.firstOrNull() }.getOrNull()?.let { cert ->
                        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }
                    }
                }
                socket.getInputStream().bufferedReader(Charsets.UTF_8).forEachLine { line ->
                    received.add(line)
                    if (!intercept(this, line)) handle(line)
                }
            } catch (_: Exception) {
            }
            sessions.remove(this)
        }

        private fun welcome() {
            if (welcomed || nick == "*" || !user || negotiating) return
            welcomed = true
            num("001", ":Bienvenido a la red de pruebas $nick")
            num("004", "irc.prueba $version iow biklmnopstv")
            num("005", "PREFIX=(qaohv)~&@%+ CHANTYPES=# CHANMODES=beI,k,l,imnpst NETWORK=Pruebas MODES=4 :are supported by this server")
            num("422", ":No hay mensaje del día")
            // UnrealIRCd: un inicio de sesión empezado y no conseguido se da por cancelado al terminar de entrar,
            // aunque ya se haya dicho que no con un 904.
            if (unreal && saslOpen) num("906", ":SASL authentication aborted")
            // Como Ergo con «auto» o UnrealIRCd con «auto-login»: a quien llega con el certificado de un operador, se le da sin pedirlo.
            if (certfp != null && opers.values.any { it.auto && it.certfp == certfp }) grantOper()
        }

        private fun grantOper() {
            oper = true
            if (unreal) {
                send(":$nick MODE $nick :+o")
                num("008", "+bBcdfkqsSoO :Server notice mask")
                num("381", ":You are now an IRC Operator")
            } else {
                num("381", ":You are now an IRC operator")
                send(":$mask MODE $nick +o")
            }
        }

        private fun tags(): String = if ("server-time" in acked) "@time=${Instant.now()};msgid=m${++msgSeq} " else ""

        private fun handle(line: String) {
            val cmd = line.substringBefore(' ').uppercase()
            val rest = line.substringAfter(' ', "")
            val trailing = if (rest.contains(" :")) rest.substringAfter(" :") else if (rest.startsWith(":")) rest.substring(1) else rest.substringAfterLast(' ')
            val first = rest.substringBefore(' ')
            when (cmd) {
                "CAP" -> when (first.uppercase()) {
                    "LS" -> {
                        negotiating = true
                        send(":irc.prueba CAP * LS :$caps")
                    }
                    "REQ" -> {
                        acked.addAll(trailing.split(' ').filter { it.isNotEmpty() })
                        send(":irc.prueba CAP * ACK :$trailing")
                    }
                    "END" -> {
                        negotiating = false
                        welcome()
                    }
                }
                "AUTHENTICATE" -> if (first == "PLAIN" || first == "EXTERNAL") {
                    mech = first
                    saslOpen = true
                    send("AUTHENTICATE +")
                } else if (mech == "EXTERNAL") {
                    // Quién es lo dice el certificado de la conexión, no lo que mande.
                    val account = certfp?.let { certAccounts[it] }
                    if (account == null) num("904", ":SASL authentication failed") else {
                        num("900", "$mask $account :Has iniciado sesión como $account")
                        num("903", ":Autenticación correcta")
                        saslOpen = false
                    }
                } else if (!plainOk) {
                    num("904", ":SASL authentication failed")
                } else {
                    saslPayload = first
                    num("900", "$mask cuenta :Has iniciado sesión como cuenta")
                    num("903", ":Autenticación correcta")
                    saslOpen = false
                }
                "OPER" -> {
                    val words = rest.split(' ').filter { it.isNotEmpty() }
                    val password = if (words.size > 1) trailing else ""
                    val known = opers[words.getOrElse(0) { "" }]
                    val only = operNotice
                    when {
                        only != null -> if (only.isNotEmpty()) send(":irc.prueba NOTICE $nick :$only")
                        oper -> if (unreal) send(":irc.prueba NOTICE $nick :*** You are already an IRC operator") else grantOper()
                        known == null -> num("491", ":No O-lines for your host")
                        (known.certfp != null && known.certfp != certfp) || (known.password != null && known.password != password) ->
                            if (unreal) num("464", ":Password Incorrect") else num("491", ":No O-lines for your host")
                        else -> grantOper()
                    }
                }
                "NICK" -> {
                    val wanted = first.removePrefix(":")
                    if (taken.any { it.equals(wanted, ignoreCase = true) }) {
                        send(":irc.prueba 433 $nick $wanted :Nickname is already in use")
                    } else if (welcomed) {
                        send(":$mask NICK $wanted")
                        nick = wanted
                    } else {
                        nick = wanted
                        welcome()
                    }
                }
                "USER" -> {
                    user = true
                    welcome()
                }
                "PING" -> if (!deaf) send(":irc.prueba PONG irc.prueba :$trailing")
                "JOIN" -> for (chan in first.split(',')) {
                    if (chan == "#prohibido") {
                        send(":irc.prueba 474 $nick $chan :Cannot join channel (+b)")
                        continue
                    }
                    joined.add(chan)
                    send(":$mask JOIN $chan")
                    num("332", "$chan :Tema de $chan")
                    num("353", "= $chan :@ana +pepe luis")
                    num("353", "= $chan :~Roger $nick")
                    num("366", "$chan :End of /NAMES list.")
                }
                "MODE" -> if (first.equals(nick, ignoreCase = true)) {
                    // Los modos propios: consultarlos o renunciar al de operador.
                    if (!rest.contains(' ')) num("221", if (oper) "+io" else "+i")
                    else if (rest.substringAfter(' ').startsWith("-o") && oper) {
                        oper = false
                        send(":$mask MODE $nick -o")
                    }
                } else if (!rest.contains(' ')) num("324", "$first +nt")
                "PART" -> {
                    joined.remove(first)
                    send(":$mask PART $first")
                }
                "PRIVMSG", "NOTICE" -> if ("echo-message" in acked) send("${tags()}:$mask $cmd $first :$trailing")
                "CHATHISTORY" -> {
                    val target = rest.split(' ').getOrElse(1) { "" }
                    send(":irc.prueba BATCH +h1 chathistory $target")
                    val texts = (history[target.lowercase()] ?: emptyList()).map { (who, text, time) -> time to "@batch=h1;time=${Instant.ofEpochMilli(time)};msgid=h$time :$who!u@host PRIVMSG $target :$text" }
                    val events = (pastEvents[target.lowercase()] ?: emptyList()).map { (time, raw) -> time to "@batch=h1;time=${Instant.ofEpochMilli(time)};msgid=e$time $raw" }
                    for ((_, line) in (texts + events).sortedBy { it.first }) send(line)
                    send(":irc.prueba BATCH -h1")
                }
                "WHOIS" -> {
                    val who = first
                    if (who == "nadie") {
                        num("401", "$who :No such nick")
                        num("318", "$who :End of /WHOIS list.")
                    } else {
                        num("311", "$who usuario casa.example * :Nombre Real")
                        num("312", "$who irc.prueba :Servidor de pruebas")
                        num("319", "$who :@#general +#musica")
                        num("330", "$who cuenta_$who :is logged in as")
                        num("317", "$who 120 1700000000 :seconds idle, signon time")
                        num("671", "$who :is using a secure connection")
                        num("318", "$who :End of /WHOIS list.")
                    }
                }
                "LIST" -> {
                    val refusal = listRefusal
                    val wait = listAfter
                    if (refusal != null) num(refusal.substringBefore(' '), refusal.substringAfter(' '))
                    else if (wait > 0 && System.currentTimeMillis() - since < wait * 1000L) {
                        num("421", "LIST :You must be connected for at least $wait seconds before you can use this command")
                    } else {
                        num("321", "Channel :Users  Name")
                        for ((name, users, topic) in channels) num("322", "$name $users :$topic")
                        num("323", ":End of /LIST")
                    }
                }
                "ISON" -> num("303", ":" + rest.removePrefix(":").split(' ').filter { n -> n.isNotEmpty() && (taken.any { it.equals(n, ignoreCase = true) } || sessions.any { it.nick.equals(n, ignoreCase = true) }) }.joinToString(" "))
                "AWAY" -> if (rest.isEmpty()) num("305", ":You are no longer marked as being away") else num("306", ":You have been marked as being away")
                "QUIT" -> close()
            }
        }
    }

    /** Un servidor cifrado que pide certificado al cliente y acepta el que traiga (como en IRC: solo importa su huella). */
    private fun secureServer(): ServerSocket {
        val own = Certs.client(Certs.generateIdentity("irc.prueba"))
        val keys = object : X509ExtendedKeyManager() {
            override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = if (keyType == own.key.algorithm) "servidor" else null

            override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?): String? = if (keyType == own.key.algorithm) "servidor" else null

            override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> = arrayOf("servidor")

            override fun getCertificateChain(alias: String?): Array<X509Certificate> = own.chain.toTypedArray()

            override fun getPrivateKey(alias: String?): PrivateKey = own.key

            override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null

            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        }
        val anyone = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val context = SSLContext.getInstance("TLS")
        context.init(arrayOf(keys), arrayOf(anyone), SecureRandom())
        val secure = context.serverSocketFactory.createServerSocket(0, 50, InetAddress.getLoopbackAddress()) as SSLServerSocket
        secure.wantClientAuth = true
        return secure
    }

    init {
        thread(isDaemon = true, name = "fake-ircd") {
            try {
                while (true) {
                    val socket = server.accept()
                    accepted.incrementAndGet()
                    val session = Session(socket)
                    sessions.add(session)
                    thread(isDaemon = true) { session.run() }
                }
            } catch (_: Exception) {
            }
        }
    }

    /** Espera a que llegue del cliente una línea que cumpla la condición y la devuelve. */
    fun expect(what: String = "", timeoutMs: Long = 5000, test: (String) -> Boolean): String {
        val end = System.currentTimeMillis() + timeoutMs
        val seen = ArrayList<String>()
        while (true) {
            val left = end - System.currentTimeMillis()
            val line = if (left > 0) received.poll(left, TimeUnit.MILLISECONDS) else null
            if (line == null) throw AssertionError("El servidor de pruebas no ha recibido $what. Recibido: $seen")
            if (test(line)) return line
            seen.add(line)
        }
    }

    /** La sesión del cliente (espera a que se conecte y se registre). */
    fun session(timeoutMs: Long = 5000): Session {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            sessions.lastOrNull()?.let { if (it.welcomed) return it }
            Thread.sleep(10)
        }
        throw AssertionError("Ningún cliente se ha registrado en el servidor de pruebas")
    }

    override fun close() {
        runCatching { server.close() }
        for (s in sessions) s.close()
    }
}
