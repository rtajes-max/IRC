package es.rogertp.onda.core

import es.rogertp.onda.core.chat.ChatItem
import es.rogertp.onda.core.chat.ChatLayout
import es.rogertp.onda.core.model.ChatLine
import es.rogertp.onda.core.model.JoinPartMode
import es.rogertp.onda.core.model.LineKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class ChatLayoutTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private var next = 1L
    private val t0 = 1_767_323_040_000L // 2026-01-02 03:04 UTC

    private fun msg(nick: String, text: String, min: Int, self: Boolean = false) =
        ChatLine(next++, t0 + min * 60_000L, LineKind.MSG, text, nick = nick, self = self)

    private fun ev(kind: LineKind, nick: String, min: Int, talker: Boolean = false) =
        ChatLine(next++, t0 + min * 60_000L, kind, "$nick …", nick = nick, noise = true, talker = talker)

    @Test
    fun agrupaMensajesDelMismoAutor() {
        val items = ChatLayout.build(listOf(msg("ana", "hola", 0), msg("Ana", "qué tal", 1), msg("luis", "bien", 2), msg("ana", "me alegro", 20)), zone = utc)
        assertTrue(items[0] is ChatItem.Day)
        val m = items.filterIsInstance<ChatItem.Message>()
        assertEquals(listOf(true to false, false to true, true to true, true to true), m.map { it.first to it.last })
    }

    @Test
    fun separaPorDiasYPorTiempo() {
        val items = ChatLayout.build(listOf(msg("ana", "a", 0), msg("ana", "b", 10), msg("ana", "c", 24 * 60)), zone = utc)
        assertEquals(2, items.count { it is ChatItem.Day })
        assertTrue(items.filterIsInstance<ChatItem.Message>().all { it.first && it.last })
    }

    @Test
    fun resumeEntradasYSalidas() {
        val lines = listOf(
            msg("ana", "hola", 0),
            ev(LineKind.JOIN, "luis", 1), ev(LineKind.JOIN, "pepe", 1), ev(LineKind.QUIT, "eva", 2), ev(LineKind.JOIN, "tom", 2), ev(LineKind.PART, "tom", 3),
            msg("ana", "cuánta gente", 4),
        )
        val items = ChatLayout.build(lines, zone = utc)
        val events = items.filterIsInstance<ChatItem.Events>().single()
        assertEquals("luis y pepe han entrado · eva ha salido · tom ha entrado y salido", events.summary)
        // Los avisos cortan la tanda: el segundo mensaje de ana vuelve a llevar su nombre.
        assertTrue(items.filterIsInstance<ChatItem.Message>().all { it.first })
        assertEquals("a, b y 3 más han entrado", ChatLayout.summarize("abcde".map { ev(LineKind.JOIN, it.toString(), 0) }))
    }

    @Test
    fun filtraElRuido() {
        val lines = listOf(msg("ana", "hola", 0), ev(LineKind.JOIN, "luis", 1), ev(LineKind.QUIT, "eva", 2, talker = true), msg("ana", "adiós", 3))
        assertEquals(0, ChatLayout.build(lines, JoinPartMode.NONE, zone = utc).count { it is ChatItem.System || it is ChatItem.Events })
        val talkers = ChatLayout.build(lines, JoinPartMode.TALKERS, zone = utc)
        assertEquals("eva", (talkers.single { it is ChatItem.System } as ChatItem.System).line.nick)
        // Sin avisos por medio, los dos mensajes de ana quedan agrupados.
        assertEquals(listOf(true, false), ChatLayout.build(lines, JoinPartMode.NONE, zone = utc).filterIsInstance<ChatItem.Message>().map { it.first })
    }

    @Test
    fun rayaDeNoLeidos() {
        val a = msg("ana", "leído", 0)
        val b = msg("yo", "mío", 1, self = true)
        val c = msg("ana", "nuevo", 2)
        val d = msg("ana", "otro", 3)
        val items = ChatLayout.build(listOf(a, b, c, d), readMarker = a.id, zone = utc)
        val at = items.indexOf(ChatItem.Unread)
        assertEquals(c.id, (items[at + 1] as ChatItem.Message).line.id)
        assertTrue((items[at + 1] as ChatItem.Message).first)
        // Si todo es nuevo no hace falta raya.
        assertEquals(-1, ChatLayout.build(listOf(c, d), readMarker = 0, zone = utc).indexOf(ChatItem.Unread))
        assertEquals("03:04", ChatLayout.clock(t0, utc))
    }
}
