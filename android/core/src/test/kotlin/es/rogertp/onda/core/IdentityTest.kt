package es.rogertp.onda.core

import es.rogertp.onda.core.model.Identity
import es.rogertp.onda.core.model.Nicks
import es.rogertp.onda.core.model.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityTest {
    @Test
    fun identQueAceptaCualquierServidor() {
        assertEquals("onda", Identity.cleanUser("onda"))
        assertEquals("Jose.98", Identity.cleanUser("José.98!"))
        assertEquals("nino_mono", Identity.cleanUser("niño_mono"))
        // Empieza por letra o número, sin espacios ni arrobas, y no pasa de diez letras.
        assertEquals("epos-1", Identity.cleanUser("-_.epos-1"))
        assertEquals("micorreo", Identity.cleanUser("mi correo@"))
        assertEquals("abcdefghij", Identity.cleanUser("abcdefghijklmnop"))
        assertEquals("", Identity.cleanUser("¡¿@!?"))
        assertEquals(Identity.DEFAULT_USER, Identity.cleanUser(Settings().username))
    }

    @Test
    fun textosDeUnaSolaLinea() {
        assertEquals("Rogelio, el del 3º", Identity.cleanText("Rogelio,\n el del\u0002 3º\r", Identity.REALNAME_MAX))
        assertEquals(Identity.REALNAME_MAX, Identity.cleanText("x".repeat(200), Identity.REALNAME_MAX).length)
        assertEquals("", Identity.cleanText("", Identity.QUIT_MAX))
    }

    @Test
    fun apodos() {
        assertEquals("EpOs", Nicks.clean("EpOs"))
        assertEquals("El_Roger", Nicks.clean("El Roger"))
        assertTrue(Nicks.valid("EpOs_"))
        assertFalse(Nicks.valid("#EpOs"))
        assertTrue(Nicks.same("EPOS", "epos"))
    }
}
