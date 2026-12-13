package es.rogertp.onda.core.engine

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Un servidor IRC de mentira para las pruebas: escucha en un puerto local y contesta lo imprescindible
 * (registro, capacidades, cuenta, canales, eco de mensajes, historial, lista de canales, WHOIS).
 */
class FakeIrcd(private val caps: String = "server-time message-tags multi-prefix batch echo-message draft/chathistory draft/event-playback sasl=PLAIN") : Closeable {
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort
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
        var nick = "*"
        var user = false
        var welcomed = false
        var negotiating = false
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
                "AUTHENTICATE" -> if (first == "PLAIN") send("AUTHENTICATE +") else {
                    saslPayload = first
                    num("900", "$mask cuenta :Has iniciado sesión como cuenta")
                    num("903", ":Autenticación correcta")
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
                "MODE" -> if (!rest.contains(' ')) num("324", "$first +nt")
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
                    num("321", "Channel :Users  Name")
                    for ((name, users, topic) in channels) num("322", "$name $users :$topic")
                    num("323", ":End of /LIST")
                }
                "ISON" -> num("303", ":" + rest.removePrefix(":").split(' ').filter { n -> n.isNotEmpty() && (taken.any { it.equals(n, ignoreCase = true) } || sessions.any { it.nick.equals(n, ignoreCase = true) }) }.joinToString(" "))
                "AWAY" -> if (rest.isEmpty()) num("305", ":You are no longer marked as being away") else num("306", ":You have been marked as being away")
                "QUIT" -> close()
            }
        }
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
