package es.rogertp.onda.core.model

import es.rogertp.onda.core.irc.Irc
import kotlinx.serialization.Serializable

/** Una red guardada por el usuario. */
@Serializable
data class NetworkConfig(
    /** Identificador interno estable (solo letras, números y guiones). */
    val id: String,
    val name: String,
    val host: String,
    val port: Int = 6697,
    val tls: Boolean = true,
    /** Vacío: se usa el apodo general de los ajustes. */
    val nick: String = "",
    /** Ident y nombre real solo para esta red. Vacíos: los generales de los ajustes. */
    val username: String = "",
    val realname: String = "",
    /** Contraseña del servidor (PASS), poco habitual. */
    val password: String = "",
    val saslAccount: String = "",
    val saslPassword: String = "",
    val autojoin: List<String> = emptyList(),
    val allowInvalidCert: Boolean = false,
    val autoconnect: Boolean = true,
    /**
     * Huella del certificado de cliente guardado que se presenta al conectar a esta red (solo con conexión
     * cifrada). Vacío: ninguno. El certificado y su clave viven en el almacén de certificados, no aquí.
     */
    val cert: String = "",
    /** Iniciar sesión en la cuenta con el certificado (SASL EXTERNAL); si la red aún no lo conoce, se prueba la contraseña. */
    val saslExternal: Boolean = false,
    /** Nombre de operador de red en este servidor. Vacío: aquí no se es operador. */
    val operName: String = "",
    /** Contraseña de operador, si el servidor la pide además del certificado (o en su lugar). */
    val operPassword: String = "",
    /** Pedir el estado de operador nada más conectar (si no, a mano con /oper). */
    val operAuto: Boolean = true,
)

@Serializable
enum class ThemeMode { SYSTEM, LIGHT, DARK }

@Serializable
enum class ChatStyle { BUBBLES, COMPACT }

/** Qué entradas, salidas y desconexiones se ven en los canales. */
@Serializable
enum class JoinPartMode { ALL, TALKERS, NONE }

@Serializable
data class Settings(
    val nick: String = "",
    /** Apodo de repuesto por si el primero está ocupado al conectar. Vacío: se prueba el mismo con «_» detrás. */
    val altNick: String = "",
    /** Ident: el nombre de usuario que va delante de la arroba en la dirección (usuario@servidor). */
    val username: String = Identity.DEFAULT_USER,
    /** Lo que aparece como «nombre real» en la ficha (whois). */
    val realname: String = Identity.DEFAULT_REALNAME,
    /** Lo que ven los demás al desconectar. */
    val quitMessage: String = "Onda IRC",
    val theme: ThemeMode = ThemeMode.SYSTEM,
    /** Colores del fondo de pantalla del sistema (Android 12+) en vez del azul de Onda. */
    val dynamicColor: Boolean = false,
    val chatStyle: ChatStyle = ChatStyle.BUBBLES,
    /** Tamaño del texto de los mensajes respecto al normal (1.0). */
    val textScale: Float = 1f,
    val joinParts: JoinPartMode = JoinPartMode.TALKERS,
    val enterSends: Boolean = true,
    val notifyMentions: Boolean = true,
    val notifyPrivates: Boolean = true,
    /** Mantener la conexión con la app en segundo plano (servicio con notificación fija). */
    val keepConnected: Boolean = true,
    /** Nicks o máscaras (nick!usuario@host, con comodines) cuyos mensajes no se muestran. */
    val ignore: List<String> = emptyList(),
    /** Chats silenciados (clave de [BufferId.toString]). */
    val muted: List<String> = emptyList(),
    val awayMessage: String = "Ahora no estoy",
)

/** Todo lo que se guarda en disco. */
@Serializable
data class AppConfig(
    val settings: Settings = Settings(),
    val networks: List<NetworkConfig> = emptyList(),
    /** El usuario ya ha pasado la pantalla de bienvenida. */
    val onboarded: Boolean = false,
)

enum class ConnState { DISCONNECTED, CONNECTING, CONNECTED }

/** Estado de una red para la interfaz. */
data class NetworkStatus(
    val id: String,
    val name: String,
    val state: ConnState = ConnState.DISCONNECTED,
    val nick: String = "",
    /** Retardo con el servidor en milisegundos (-1 si no se conoce). */
    val lagMs: Int = -1,
    val away: Boolean = false,
    /** Momento (ms) del próximo intento de conexión; 0 si no hay ninguno programado. */
    val retryAt: Long = 0,
    /** Último error de conexión, en castellano llano; vacío si no hay. */
    val error: String = "",
    /** La red ofrece historial (al volver se recuperan los mensajes perdidos). */
    val hasHistory: Boolean = false,
    /** El usuario quiere esta red conectada (aunque ahora mismo no lo esté y se esté reintentando). */
    val wanted: Boolean = false,
    /** Apartada: se dejó al pasar a otra red. Sigue guardada, pero sus chats no salen en las listas. */
    val aside: Boolean = false,
    /** Apodo que se quiere aquí y ahora mismo está ocupado: se cogerá en cuanto quede libre. Vacío si no hay. */
    val pendingNick: String = "",
    /** Ahora mismo se es operador de esta red. */
    val oper: Boolean = false,
    /** La red tiene guardado un nombre de operador: se puede pedir el estado. */
    val canOper: Boolean = false,
    /**
     * Se ha iniciado sesión con la contraseña porque la red aún no conoce el certificado: se puede dar de alta
     * en la cuenta (véase ChatEngine.enrollCert).
     */
    val certUnknown: Boolean = false,
)

enum class BufferKind { STATUS, CHANNEL, QUERY }

/** Identifica un chat: la red y el nombre (canal o nick) sin distinguir mayúsculas. */
data class BufferId(val network: String, val key: String) {
    val isStatus: Boolean get() = key == STATUS

    override fun toString(): String = "$network $key"

    companion object {
        const val STATUS = "*"

        fun of(network: String, name: String): BufferId = BufferId(network, Irc.lower(name))

        fun status(network: String): BufferId = BufferId(network, STATUS)

        fun parse(s: String): BufferId? {
            val sp = s.indexOf(' ')
            return if (sp <= 0 || sp == s.length - 1) null else BufferId(s.substring(0, sp), s.substring(sp + 1))
        }
    }
}

enum class LineKind {
    MSG, ACTION, NOTICE, INFO, ERROR, JOIN, PART, QUIT, KICK, NICK, TOPIC, MODE, SERVER, CTCP;

    /** Líneas que escribe una persona (cuentan como no leídas y agrupan por autor). */
    val isMessage: Boolean get() = this == MSG || this == ACTION || this == NOTICE
}

/** Una línea de un chat. */
data class ChatLine(
    /** Número único y creciente dentro de la app. */
    val id: Long,
    /** Momento en milisegundos. */
    val time: Long,
    val kind: LineKind,
    val text: String,
    val nick: String = "",
    /** Prefijo de quien escribe en el canal (@, +…). */
    val prefix: String = "",
    val self: Boolean = false,
    /** Te menciona o es un privado. */
    val highlight: Boolean = false,
    /** Viene del historial del servidor (no del directo). */
    val history: Boolean = false,
    val msgid: String = "",
    /** Entrada, salida o desconexión de otra persona (se puede ocultar). */
    val noise: Boolean = false,
    /** Esa persona había hablado en el canal en los últimos diez minutos. */
    val talker: Boolean = false,
    /** Dato secundario (p. ej. usuario@máquina). */
    val detail: String = "",
)

data class ChannelUser(val nick: String, val prefix: String = "", val away: Boolean = false)

/** Resumen de un chat para la lista. */
data class ChatSummary(
    val id: BufferId,
    val title: String,
    val kind: BufferKind,
    val networkName: String = "",
    val unread: Int = 0,
    val mentions: Int = 0,
    val lastText: String = "",
    val lastNick: String = "",
    val lastKind: LineKind? = null,
    val lastSelf: Boolean = false,
    val lastTime: Long = 0,
    /** En canales: sigues dentro. En privados: siempre true. */
    val joined: Boolean = true,
    val muted: Boolean = false,
    val users: Int = 0,
)

/** El contenido de un chat abierto. */
data class BufferState(
    val id: BufferId,
    val title: String,
    val kind: BufferKind,
    val networkName: String = "",
    val lines: List<ChatLine> = emptyList(),
    val users: List<ChannelUser> = emptyList(),
    val topic: String = "",
    val joined: Boolean = true,
    /** Tu prefijo en el canal (@, %, +…), vacío si no tienes ninguno. */
    val myPrefix: String = "",
    val myNick: String = "",
    /** Modos del canal (letra → parámetro o vacío). */
    val modes: Map<Char, String> = emptyMap(),
    /** Última línea leída: lo posterior se marca como «mensajes nuevos». */
    val readMarker: Long = Long.MAX_VALUE,
    val connected: Boolean = true,
    val muted: Boolean = false,
) {
    val isOp: Boolean get() = myPrefix.any { it == '@' || it == '~' || it == '&' }
    val isHalfOp: Boolean get() = isOp || myPrefix.contains('%')
}

/** Un canal de la lista de canales de una red. */
data class ChannelListEntry(val name: String, val users: Int, val topic: String)

data class ChannelListState(
    val loading: Boolean = false,
    val received: Int = 0,
    val channels: List<ChannelListEntry> = emptyList(),
    val error: String = "",
    /** Momento (ms) en que se recibió la lista completa; 0 si aún no hay. */
    val at: Long = 0,
    /**
     * La red no da la lista a quien acaba de llegar: momento (ms) en que la app la pedirá sola. 0 si no se está
     * esperando por eso. Mientras se espera, [loading] sigue puesto.
     */
    val retryAt: Long = 0,
    /** Los segundos que esa red exige llevar conectado. */
    val need: Int = 0,
)

/** Lo que se sabe de una persona tras pedir su información (WHOIS). */
data class WhoisInfo(
    val nick: String,
    val loading: Boolean = true,
    val found: Boolean = true,
    val user: String = "",
    val host: String = "",
    val realname: String = "",
    val server: String = "",
    val account: String = "",
    val channels: List<String> = emptyList(),
    val away: String? = null,
    val idleSeconds: Long = -1,
    val signon: Long = 0,
    val secure: Boolean = false,
    val oper: Boolean = false,
    val extra: List<String> = emptyList(),
)
