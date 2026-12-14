package es.rogertp.onda

import es.rogertp.onda.core.model.BufferId
import es.rogertp.onda.core.model.BufferKind
import es.rogertp.onda.core.model.BufferState
import es.rogertp.onda.core.model.Catalog
import es.rogertp.onda.core.model.ChannelListEntry
import es.rogertp.onda.core.model.ChannelListState
import es.rogertp.onda.core.model.ChannelUser
import es.rogertp.onda.core.model.ChatSummary
import es.rogertp.onda.core.model.ConnState
import es.rogertp.onda.core.model.NetworkConfig
import es.rogertp.onda.core.model.NetworkStatus
import es.rogertp.onda.core.model.Settings
import es.rogertp.onda.ui.home.HomeState
import es.rogertp.onda.core.model.ChatLine
import es.rogertp.onda.core.model.LineKind
import es.rogertp.onda.core.model.WhoisInfo

/** Datos de ejemplo para las capturas de pantalla. */
object Muestras {
    /** Las capturas se hacen «a las 12:45 de hoy» para que las horas salgan siempre igual. */
    val ahora: Long = run {
        val c = java.util.Calendar.getInstance()
        c.set(java.util.Calendar.HOUR_OF_DAY, 12)
        c.set(java.util.Calendar.MINUTE, 45)
        c.set(java.util.Calendar.SECOND, 0)
        c.timeInMillis
    }

    private var id = 1L
    private fun min(m: Int) = ahora - m * 60_000L

    private fun msg(nick: String, text: String, ago: Int, prefix: String = "", self: Boolean = false, hl: Boolean = false, kind: LineKind = LineKind.MSG) =
        ChatLine(id++, min(ago), kind, text, nick = nick, prefix = prefix, self = self, highlight = hl)

    private fun ev(kind: LineKind, nick: String, text: String, ago: Int) =
        ChatLine(id++, min(ago), kind, text, nick = nick, noise = true, talker = true, detail = "$nick@red.example")

    val usuarios = listOf(
        ChannelUser("Roger", "~"), ChannelUser("ana", "@"), ChannelUser("ChanServ", "@"), ChannelUser("marta", "+"), ChannelUser("pepe", "+"),
        ChannelUser("carlos_82"), ChannelUser("Eva"), ChannelUser("luis"), ChannelUser("nerea", away = true), ChannelUser("rogelio"), ChannelUser("Tomás"), ChannelUser("zoe"),
    )

    val canal = BufferState(
        id = BufferId.of("rogernet", "#general"),
        title = "#general",
        kind = BufferKind.CHANNEL,
        networkName = "RogerNet",
        users = usuarios,
        topic = "Bienvenidos a #general · Normas en https://rogertp.es/normas · Pasaos también por #musica",
        myNick = "rogelio",
        modes = mapOf('n' to "", 't' to ""),
        lines = listOf(
            ChatLine(id++, min(60 * 26), LineKind.TOPIC, "Tema: Bienvenidos a #general · Normas en https://rogertp.es/normas"),
            msg("marta", "buenas noches a todos, mañana más", 60 * 26 - 4, "+"),
            msg("ana", "buenos días ☀️", 190, "@"),
            msg("ana", "¿alguien se apunta esta tarde a la partida?", 189, "@"),
            msg("luis", "yo me apunto, ¿a qué hora?", 187),
            ev(LineKind.JOIN, "pepe", "pepe ha entrado en #general", 120),
            ev(LineKind.JOIN, "Eva", "Eva ha entrado en #general", 119),
            ev(LineKind.QUIT, "zoe", "zoe ha abandonado el IRC (Ping timeout)", 118),
            msg("rogelio", "hola! acabo de llegar", 32, self = true),
            msg("rogelio", "¿de qué va la partida?", 32, self = true),
            msg("ana", "rogelio: de rol, empezamos a las 18:00 en #partida", 30, "@", hl = true),
            msg("pepe", "mira esto → https://es.wikipedia.org/wiki/IRC \u0002muy\u0002 bueno", 12, "+"),
            msg("pepe", "se ríe solo", 11, "+", kind = LineKind.ACTION),
            ChatLine(id++, min(9), LineKind.MODE, "ana da voz a luis (+v)", nick = "ana"),
            msg("luis", "gracias ana", 8, "+"),
            msg("rogelio", "perfecto, allí estaré 👍", 3, self = true),
            msg("Eva", "¡nos vemos luego!", 1),
        ),
        readMarker = Long.MAX_VALUE,
    )

    val privado = BufferState(
        id = BufferId.of("rogernet", "ana"),
        title = "ana",
        kind = BufferKind.QUERY,
        networkName = "RogerNet",
        myNick = "rogelio",
        lines = listOf(
            msg("ana", "hola rogelio, bienvenido 🙂", 50),
            msg("ana", "si tienes dudas con el canal, pregúntame", 50),
            msg("rogelio", "gracias! una cosa: ¿cómo registro mi apodo?", 44, self = true),
            msg("ana", "escribe /msg NickServ REGISTER tu-clave tu-correo", 43),
            msg("ana", "y ya nadie te lo podrá quitar", 43),
            msg("rogelio", "hecho, ya está 😀", 20, self = true),
        ),
    )

    val whoisAna = WhoisInfo(
        nick = "ana", loading = false, user = "~ana", host = "casa.example.net", realname = "Ana García", server = "irc.rogertp.es",
        account = "ana", channels = listOf("@#general", "#musica", "+#partida"), idleSeconds = 240, secure = true,
    )

    private fun chat(name: String, kind: BufferKind, text: String, nick: String, ago: Int, unread: Int = 0, mentions: Int = 0, self: Boolean = false, muted: Boolean = false, lineKind: LineKind = LineKind.MSG) =
        ChatSummary(
            id = BufferId.of("rogernet", name), title = name, kind = kind, networkName = "RogerNet", unread = unread, mentions = mentions,
            lastText = text, lastNick = nick, lastKind = lineKind, lastSelf = self, lastTime = min(ago), muted = muted, users = 12,
        )

    val chats = listOf(
        chat("#general", BufferKind.CHANNEL, "¡nos vemos luego!", "Eva", 1, unread = 3, mentions = 1),
        chat("marta", BufferKind.QUERY, "¿te apuntas el viernes a la partida?", "marta", 6, unread = 2),
        chat("ana", BufferKind.QUERY, "hecho, ya está 😀", "rogelio", 20, self = true),
        chat("#partida", BufferKind.CHANNEL, "empezamos a las 18:00, traed los dados", "marta", 47, unread = 12),
        chat("#musica", BufferKind.CHANNEL, "pone otra de Extremoduro", "pepe", 95, lineKind = LineKind.ACTION),
        chat("luis", BufferKind.QUERY, "te paso luego el enlace", "luis", 60 * 5),
        chat("#ayuda", BufferKind.CHANNEL, "gracias, ya me funciona", "carlos_82", 60 * 27, unread = 40, muted = true),
        chat("#cine", BufferKind.CHANNEL, "", "", 60 * 50).copy(lastKind = null, lastTime = 0),
    )

    val redes = listOf(NetworkStatus("rogernet", "RogerNet", ConnState.CONNECTED, nick = "rogelio", lagMs = 48, hasHistory = true, wanted = true))

    val listas = mapOf(
        "rogernet" to ChannelListState(
            at = ahora,
            channels = listOf(
                ChannelListEntry("#general", 128, "Bienvenidos a #general · Normas en https://rogertp.es/normas"),
                ChannelListEntry("#musica", 64, "¿Qué estás escuchando? Rock, pop, electrónica… todo vale"),
                ChannelListEntry("#partida", 41, "Rol y juegos de mesa · Partida los viernes a las 18:00"),
                ChannelListEntry("#cine", 37, "Estrenos, clásicos y series. Sin destripes, por favor"),
                ChannelListEntry("#ayuda", 29, "Dudas sobre la red y sobre Onda IRC"),
                ChannelListEntry("#programacion", 22, "Kotlin, TypeScript, Python y lo que surja"),
                ChannelListEntry("#galicia", 18, "Falamos de todo un pouco"),
                ChannelListEntry("#retro", 12, "Ordenadores y consolas de los 80 y 90"),
                ChannelListEntry("#futbol", 9, ""),
            ),
        ),
    )

    val inicio = HomeState(
        chats = chats,
        networks = redes,
        configs = listOf(Catalog.config(Catalog.ROGERNET)),
        settings = Settings(nick = "rogelio"),
        lists = listas,
        version = "0.4.1",
        now = ahora,
    )

    val inicioConectando = inicio.copy(
        chats = emptyList(),
        networks = listOf(NetworkStatus("rogernet", "RogerNet", ConnState.CONNECTING, nick = "rogelio", wanted = true)),
    )

    /** Recién llegado: en un canal, sin privados todavía. */
    val inicioSinPrivados = inicio.copy(chats = chats.filter { it.kind == BufferKind.CHANNEL }.map { it.copy(mentions = 0) })

    /** Dos redes, y en una el apodo está ocupado: se entra con el de repuesto hasta que quede libre. */
    val perfilOcupado = inicio.copy(
        settings = Settings(nick = "rogelio", altNick = "roge", username = "rogelio", realname = "Rogelio, el de Vigo", quitMessage = "¡Hasta luego!"),
        networks = listOf(
            NetworkStatus("rogernet", "RogerNet", ConnState.CONNECTED, nick = "rogelio", lagMs = 48, hasHistory = true, wanted = true),
            NetworkStatus("chatzona", "ChatZona", ConnState.CONNECTED, nick = "roge", lagMs = 120, pendingNick = "rogelio", wanted = true),
        ),
    )

    /** Tras cambiar de red: se está en RogerNet, y ChatZona quedó guardada, desconectada y apartada. */
    val inicioDosRedes = inicio.copy(
        networks = redes + NetworkStatus("chatzona", "ChatZona", ConnState.DISCONNECTED, nick = "rogelio", aside = true),
        configs = inicio.configs + NetworkConfig(id = "chatzona", name = "ChatZona", host = "irc.chatzona.org", port = 6667, tls = false),
    )

    /** Desconectado a mano: los chats siguen a la vista, y se dice sin alarmas. */
    val inicioDesconectado = inicio.copy(networks = listOf(NetworkStatus("rogernet", "RogerNet", ConnState.DISCONNECTED, nick = "rogelio")))
}
