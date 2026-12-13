package es.rogertp.onda.core.chat

import es.rogertp.onda.core.irc.Irc
import es.rogertp.onda.core.model.ChatLine
import es.rogertp.onda.core.model.JoinPartMode
import es.rogertp.onda.core.model.LineKind
import es.rogertp.onda.core.text.Modes
import java.util.Calendar
import java.util.TimeZone

/** Lo que se pinta en la conversación, ya agrupado: días, mensajes, avisos y tandas de entradas y salidas. */
sealed interface ChatItem {
    /** Clave estable para la lista (no cambia al llegar líneas nuevas). */
    val key: Long

    /** Separador de día. `day` son los días desde 1970 en la zona horaria local. */
    data class Day(val day: Long, val time: Long) : ChatItem {
        override val key: Long get() = -1_000_000L - day
    }

    /** Raya de «mensajes nuevos». */
    data object Unread : ChatItem {
        override val key: Long get() = Long.MIN_VALUE
    }

    /** Un mensaje de una persona. `first` y `last` dicen su lugar en la tanda de mensajes seguidos del mismo autor. */
    data class Message(val line: ChatLine, val first: Boolean, val last: Boolean) : ChatItem {
        override val key: Long get() = line.id
    }

    /** Un aviso suelto: tema, modos, expulsiones, errores, textos del servidor… */
    data class System(val line: ChatLine) : ChatItem {
        override val key: Long get() = line.id
    }

    /** Varias entradas y salidas seguidas, resumidas en una frase. */
    data class Events(val lines: List<ChatLine>, val summary: String) : ChatItem {
        override val key: Long get() = lines.first().id
    }
}

object ChatLayout {
    /** Dos mensajes del mismo autor se agrupan si no pasan más de estos milisegundos entre ellos. */
    const val GROUP_WINDOW = 5 * 60 * 1000L

    fun dayOf(time: Long, zone: TimeZone): Long = Math.floorDiv(time + zone.getOffset(time), 86_400_000L)

    private fun visible(l: ChatLine, mode: JoinPartMode): Boolean =
        !l.noise || mode == JoinPartMode.ALL || (mode == JoinPartMode.TALKERS && l.talker)

    fun build(
        lines: List<ChatLine>,
        joinParts: JoinPartMode = JoinPartMode.ALL,
        readMarker: Long = Long.MAX_VALUE,
        zone: TimeZone = TimeZone.getDefault(),
    ): List<ChatItem> {
        val out = ArrayList<ChatItem>(lines.size + 8)
        var lastDay = Long.MIN_VALUE
        var unreadPlaced = false
        var events: ArrayList<ChatLine>? = null
        // Índice en `out` del último mensaje, para poder marcarlo como «no es el último de su tanda».
        var prevMsg = -1

        fun flushEvents() {
            val ev = events ?: return
            out.add(if (ev.size == 1) ChatItem.System(ev[0]) else ChatItem.Events(ev, summarize(ev)))
            events = null
        }

        for (l in lines) {
            if (!visible(l, joinParts)) continue
            val day = dayOf(l.time, zone)
            if (day != lastDay) {
                flushEvents()
                out.add(ChatItem.Day(day, l.time))
                lastDay = day
                prevMsg = -1
            }
            if (!unreadPlaced && l.id > readMarker && !l.self && l.kind.isMessage) {
                flushEvents()
                // Sin raya si no hay nada leído por encima: todo es nuevo.
                if (out.any { it !is ChatItem.Day }) out.add(ChatItem.Unread)
                unreadPlaced = true
                prevMsg = -1
            }
            when {
                l.noise && (l.kind == LineKind.JOIN || l.kind == LineKind.PART || l.kind == LineKind.QUIT) -> {
                    (events ?: ArrayList<ChatLine>().also { events = it }).add(l)
                    prevMsg = -1
                }
                l.kind == LineKind.MSG || l.kind == LineKind.NOTICE -> {
                    flushEvents()
                    val prev = if (prevMsg >= 0) (out[prevMsg] as ChatItem.Message) else null
                    val grouped = prev != null &&
                        prev.line.kind == l.kind &&
                        prev.line.self == l.self &&
                        Irc.lower(prev.line.nick) == Irc.lower(l.nick) &&
                        l.time - prev.line.time in 0..GROUP_WINDOW
                    if (grouped) out[prevMsg] = prev!!.copy(last = false)
                    out.add(ChatItem.Message(l, first = !grouped, last = true))
                    prevMsg = out.size - 1
                }
                l.kind == LineKind.ACTION -> {
                    flushEvents()
                    out.add(ChatItem.Message(l, first = true, last = true))
                    prevMsg = -1
                }
                else -> {
                    flushEvents()
                    out.add(ChatItem.System(l))
                    prevMsg = -1
                }
            }
        }
        flushEvents()
        return out
    }

    private fun names(list: List<String>): String {
        val distinct = list.distinctBy { Irc.lower(it) }
        return if (distinct.size <= 3) Modes.enumerate(distinct) else "${distinct.take(2).joinToString(", ")} y ${distinct.size - 2} más"
    }

    /** «ana y luis han entrado · pepe ha salido». */
    fun summarize(lines: List<ChatLine>): String {
        val joined = ArrayList<String>()
        val left = ArrayList<String>()
        for (l in lines) {
            if (l.kind == LineKind.JOIN) joined.add(l.nick) else left.add(l.nick)
        }
        // Quien entra y sale en la misma tanda se cuenta aparte, para no decir dos cosas de la misma persona.
        val both = joined.filter { j -> left.any { Irc.lower(it) == Irc.lower(j) } }.distinctBy { Irc.lower(it) }
        val onlyJoined = joined.filter { j -> both.none { Irc.lower(it) == Irc.lower(j) } }
        val onlyLeft = left.filter { j -> both.none { Irc.lower(it) == Irc.lower(j) } }
        val parts = ArrayList<String>(3)
        fun plural(list: List<String>) = list.distinctBy { Irc.lower(it) }.size > 1
        if (onlyJoined.isNotEmpty()) parts.add("${names(onlyJoined)} ${if (plural(onlyJoined)) "han entrado" else "ha entrado"}")
        if (onlyLeft.isNotEmpty()) parts.add("${names(onlyLeft)} ${if (plural(onlyLeft)) "han salido" else "ha salido"}")
        if (both.isNotEmpty()) parts.add("${names(both)} ${if (both.size > 1) "han entrado y salido" else "ha entrado y salido"}")
        return parts.joinToString(" · ")
    }

    /** Hora local «HH:mm». */
    fun clock(time: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val c = Calendar.getInstance(zone)
        c.timeInMillis = time
        val h = c.get(Calendar.HOUR_OF_DAY)
        val m = c.get(Calendar.MINUTE)
        return "${if (h < 10) "0" else ""}$h:${if (m < 10) "0" else ""}$m"
    }
}
