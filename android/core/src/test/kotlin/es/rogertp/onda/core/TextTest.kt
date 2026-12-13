package es.rogertp.onda.core

import es.rogertp.onda.core.irc.Irc
import es.rogertp.onda.core.text.ModeChange
import es.rogertp.onda.core.text.ModeGroups
import es.rogertp.onda.core.text.Modes
import es.rogertp.onda.core.text.NumericView
import es.rogertp.onda.core.text.Numerics
import es.rogertp.onda.core.text.PrefixInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class TextTest {
    private fun d(setter: String, modes: String, args: List<String> = emptyList(), prefixModes: String = "ohv") =
        Modes.describe(setter, modes, args, isMe = { it == "yo" }, groups = ModeGroups("beIq", "k", "l", "imnpst"), prefixModes = prefixModes)

    @Test
    fun lineasDeModoYExpulsion() {
        assertEquals(listOf("MODE #noia +ooo ana luis pepe"), Modes.modeLines("#noia", "+o", listOf("ana", "luis", "pepe")))
        assertEquals(listOf("MODE #noia -vvv a b c", "MODE #noia -v d"), Modes.modeLines("#noia", "-v", listOf("a", "b", "c", "d"), 3))
        assertEquals(listOf("MODE #noia +b *!*@x", "MODE #noia +b *!*@y"), Modes.modeLines("#noia", "+b", listOf("*!*@x", "*!*@y"), 1))
        assertEquals(emptyList<String>(), Modes.modeLines("#noia", "+o", emptyList()))
        assertEquals(3, Modes.modesPerLine(emptyMap()))
        assertEquals(5, Modes.modesPerLine(mapOf("MODES" to "5")))
        assertEquals(12, Modes.modesPerLine(mapOf("MODES" to "")))
        assertEquals(1, Modes.targetsPerCommand(emptyMap(), "KICK"))
        assertEquals(3, Modes.targetsPerCommand(mapOf("TARGMAX" to "PRIVMSG:4,KICK:3,NOTICE:4"), "KICK"))
        assertEquals(20, Modes.targetsPerCommand(mapOf("TARGMAX" to "PRIVMSG:4,KICK:"), "kick"))
        assertEquals(1, Modes.targetsPerCommand(mapOf("TARGMAX" to "PRIVMSG:4"), "KICK"))
        assertEquals(listOf("KICK #noia pepe"), Modes.kickLines("#noia", listOf("pepe")))
        assertEquals(listOf("KICK #noia pepe :fuera"), Modes.kickLines("#noia", listOf("pepe"), " fuera "))
        assertEquals(listOf("KICK #noia ana,luis :adiós", "KICK #noia pepe :adiós"), Modes.kickLines("#noia", listOf("ana", "luis", "pepe"), "adiós", 2))
    }

    @Test
    fun mascarasYPrefijos() {
        assertEquals(PrefixInfo("qaohv", "~&@%+"), PrefixInfo.parse("(qaohv)~&@%+"))
        assertEquals(PrefixInfo("ov", "@+"), PrefixInfo.parse(null))
        assertTrue(Modes.isMask("*!*@host"))
        assertFalse(Modes.isMask("ana"))
        assertEquals("*!*@127.0.0.1", Modes.banMask("ana", "~ana@127.0.0.1"))
        assertEquals("ana!*@*", Modes.banMask("ana", null))
        assertEquals("*!~ana@a.b.example.org", Modes.banMask("ana", "~ana@a.b.example.org", 0))
        assertEquals("*!*ana@a.b.example.org", Modes.banMask("ana", "~ana@a.b.example.org", 1))
        assertEquals("*!*ana@*.b.example.org", Modes.banMask("ana", "~ana@a.b.example.org", 3))
        assertEquals("*!*@*.b.example.org", Modes.banMask("ana", "~ana@a.b.example.org", 4))
        assertEquals("*!*@10.0.0.*", Modes.banMask("ana", "x@10.0.0.7", 4))
        assertEquals(
            listOf(ModeChange(true, 'o', "ana"), ModeChange(true, 'b', "*!*@x"), ModeChange(false, 'l'), ModeChange(true, 'b', "*!*@y"), ModeChange(true, 'k', "clave")),
            Modes.parseChanges("+ob-l+bk", listOf("ana", "*!*@x", "*!*@y", "clave"), ModeGroups("beI", "k", "l", "imnpst"), "ohv"),
        )
    }

    @Test
    fun modosEnCastellano() {
        assertEquals("luis da op a ana, pepe y eva (+ooo)", d("luis", "+ooo", listOf("ana", "pepe", "eva")))
        assertEquals("luis quita la voz a ana (-v)", d("luis", "-v", listOf("ana")))
        assertEquals("luis da op a ana y quita la voz a pepe (+o-v)", d("luis", "+o-v", listOf("ana", "pepe")))
        assertEquals("luis te quita el op: ya no eres operador (-o)", d("luis", "-o", listOf("yo")))
        assertEquals("ChanServ te da op: ya eres operador (+o)", d("ChanServ", "+o", listOf("yo")))
        assertEquals("luis da op a ana y te da op: ya eres operador (+oo)", d("luis", "+oo", listOf("ana", "yo")))
        assertEquals("Vetas a *!*@host (+b)", d("yo", "+b", listOf("*!*@host")))
        assertEquals("Reservas el tema a los operadores y cierras el canal a mensajes de fuera (+tn)", d("yo", "+tn"))
        assertEquals("luis pone la clave «secreta» y limita el canal a 20 usuarios (+kl)", d("luis", "+kl", listOf("secreta", "20")))
        assertEquals("luis quita la clave y quita el límite de usuarios (-kl)", d("luis", "-kl", listOf("secreta")))
        assertEquals("luis modera el canal (solo hablan op y voz) y quita el «solo por invitación» (+m-i)", d("luis", "+m-i"))
        assertEquals("luis añade una excepción de veto para *!*@casa (+e)", d("luis", "+e", listOf("*!*@casa")))
        assertEquals("luis pone +Z (+Z)", d("luis", "+Z"))
        assertEquals("x da fundador a ana (+q)", d("x", "+q", listOf("ana"), prefixModes = "qov"))
        assertEquals("x silencia a *!*@h (+q)", d("x", "+q", listOf("*!*@h")))
    }

    @Test
    fun numericos() {
        val utc = TimeZone.getTimeZone("UTC")
        fun n(line: String) = Numerics.describe(Irc.parse(line)!!, utc)
        assertEquals(NumericView(NumericView.Where.ACTIVE, "ana es ~a@host (Ana García)"), n(":s 311 yo ana ~a host * :Ana García"))
        assertEquals("ana lleva 2 min 5 s inactivo; conectado desde el 02/01/2026 03:04", n(":s 317 yo ana 125 1767323040 :seconds idle, signon time")!!.text)
        assertEquals(NumericView(NumericView.Where.CHANNEL, "No puedes escribir en #noia: el canal es moderado o te han vetado.", "#noia", error = true), n(":s 404 yo #noia :Cannot send to channel"))
        assertEquals(NumericView(NumericView.Where.ACTIVE, "No puedes entrar en #vip: solo se entra con invitación.", error = true), n(":s 473 yo #vip :Cannot join channel (+i)"))
        assertEquals("Tema puesto por luis el 02/01/2026 03:04", n(":s 333 yo #noia luis!l@h 1767323040")!!.text)
        assertNull(n(":s 372 yo :- mensaje del día"))
        assertEquals("3 d 2 h", Numerics.duration(3 * 86400 + 2 * 3600 + 50))
        assertEquals("40 s", Numerics.duration(40))
    }
}
