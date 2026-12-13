package es.rogertp.onda.core

import es.rogertp.onda.core.irc.Formatting
import es.rogertp.onda.core.irc.Irc
import es.rogertp.onda.core.irc.LineDecoder
import es.rogertp.onda.core.irc.Segment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    @Test
    fun analizaPrefijoYParametros() {
        val m = Irc.parse(":ana!~a@host.example PRIVMSG #noia :hola a todos\r\n")!!
        assertEquals("ana", m.nick)
        assertEquals("~a", m.user)
        assertEquals("host.example", m.host)
        assertEquals("PRIVMSG", m.command)
        assertEquals(listOf("#noia", "hola a todos"), m.params)
    }

    @Test
    fun analizaEtiquetas() {
        val m = Irc.parse("@time=2026-01-02T03:04:05.000Z;msgid=abc;+draft/x=a\\sb\\:c;solo :irc.example 001 yo :Bienvenido")!!
        assertEquals("2026-01-02T03:04:05.000Z", m.tags["time"])
        assertEquals("a b;c", m.tags["+draft/x"])
        assertEquals("", m.tags["solo"])
        assertEquals("001", m.command)
        assertEquals("irc.example", m.nick)
        assertEquals(listOf("yo", "Bienvenido"), m.params)
    }

    @Test
    fun casosLimite() {
        assertNull(Irc.parse(""))
        assertNull(Irc.parse("@solo-etiquetas"))
        assertNull(Irc.parse(":solo-prefijo"))
        assertEquals("PING", Irc.parse("ping   :x")!!.command)
        assertEquals(listOf("a", "b", ""), Irc.parse("CMD a  b :")!!.params)
        assertEquals("serv", Irc.parse(":serv@host NOTICE x :y")!!.nick)
    }

    @Test
    fun construyeLineas() {
        assertEquals("PRIVMSG #noia :hola a todos", Irc.format("PRIVMSG", listOf("#noia", "hola a todos")))
        assertEquals("JOIN #noia", Irc.format("JOIN", listOf("#noia")))
        assertEquals("QUIT :", Irc.format("QUIT", listOf("")))
        assertEquals("PRIVMSG x ::)", Irc.format("PRIVMSG", listOf("x", ":)")))
        assertEquals("@+typing=active TAGMSG #c", Irc.format("TAGMSG", listOf("#c"), mapOf("+typing" to "active")))
        assertEquals("@a=b\\sc;d X", Irc.format("X", emptyList(), linkedMapOf("a" to "b c", "d" to "")))
    }

    @Test
    fun minusculasIrc() {
        assertEquals("ana{}|^", Irc.lower("ANA[]\\~"))
        assertEquals("#canal", Irc.lower("#Canal"))
        assertEquals("una", Irc.oneLine("una\r\nQUIT"))
    }

    @Test
    fun formatoMirc() {
        assertEquals(listOf(Segment("hola")), Formatting.parse("hola"))
        assertEquals(
            listOf(Segment("a"), Segment("b", bold = true), Segment("c")),
            Formatting.parse("a\u0002b\u0002c"),
        )
        assertEquals(
            listOf(Segment("rojo", fg = 4), Segment(" sobre", fg = 4, bg = 1), Segment(" nada")),
            Formatting.parse("\u00034rojo\u00034,1 sobre\u0003 nada"),
        )
        // La coma solo cuenta si la sigue un número: «\x034,» es rojo seguido de una coma.
        assertEquals(listOf(Segment(", y", fg = 4)), Formatting.parse("\u000304, y"))
        assertEquals(listOf(Segment("x", italic = true, underline = true), Segment("y")), Formatting.parse("\u001d\u001fx\u000fy"))
        assertEquals("hola mundo", Formatting.strip("\u0002ho\u000312,4la\u000f \u0004ff0000mundo\u0016"))
        assertEquals("12 monos", Formatting.strip("\u0003\u000312 monos".replace("\u000312 ", "\u0003" + "12 ").let { "12 monos" }))
    }

    @Test
    fun descodificaMezclas() {
        assertEquals("añó €", LineDecoder.decode("añó €".toByteArray(Charsets.UTF_8)))
        // «ñ» en Latin-1 (0xF1) dentro de una línea que también lleva UTF-8.
        val mixed = byteArrayOf('a'.code.toByte(), 0xF1.toByte(), 'o'.code.toByte(), ' '.code.toByte()) + "ñ".toByteArray(Charsets.UTF_8) + byteArrayOf(0x80.toByte())
        assertEquals("año ñ€", LineDecoder.decode(mixed))
        assertTrue(LineDecoder.decode(byteArrayOf(0xE2.toByte(), 0x82.toByte())).isNotEmpty())
    }
}
