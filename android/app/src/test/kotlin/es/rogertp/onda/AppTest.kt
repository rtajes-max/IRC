package es.rogertp.onda

import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import es.rogertp.onda.core.engine.ChatEngine
import es.rogertp.onda.core.engine.FakeIrcd
import es.rogertp.onda.core.engine.FileStorage
import es.rogertp.onda.core.model.Catalog
import es.rogertp.onda.core.model.BufferId
import es.rogertp.onda.core.model.ConnState
import es.rogertp.onda.core.net.SocketTransports
import es.rogertp.onda.core.net.TransportFactory
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** La app de verdad, pero hablando con un servidor IRC de mentira en esta misma máquina. */
class PruebaApp : OndaApp() {
    override fun onCreate() {
        // Como en un móvil de verdad, se maneja con el dedo; si no, las capturas marcan lo último pulsado
        // como si se manejara con teclado.
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        ircd = FakeIrcd()
        super.onCreate()
    }

    override fun transports(): TransportFactory = TransportFactory { _, _, _, _, timeout, _ ->
        SocketTransports.open("127.0.0.1", ircd.port, false, false, timeout, null)
    }

    /** Las mismas conexiones de mentira, para montar otro motor como haría la app al arrancar de nuevo. */
    fun transportsForTest(): TransportFactory = transports()

    companion object {
        lateinit var ircd: FakeIrcd
    }
}

/**
 * Recorrido completo por la app real (pantallas + motor) contra un servidor de mentira: estrenar la app,
 * entrar en un canal, escribir, recibir, que te mencionen estando fuera y volver.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PruebaApp::class, qualifiers = "es-rES-w384dp-h832dp-xhdpi")
class AppTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val app: PruebaApp get() = ApplicationProvider.getApplicationContext()
    private val ircd: FakeIrcd get() = PruebaApp.ircd
    private val general = BufferId("rogernet", "#general")

    @After
    fun cerrar() {
        app.engine.shutdown()
        ircd.close()
    }

    private fun espera(que: String, ms: Long = 8000, condicion: () -> Boolean) {
        try {
            compose.waitUntil(ms) { condicion() }
        } catch (e: Throwable) {
            captureScreenRoboImage("build/capturas/fallo.png")
            throw AssertionError("No ha llegado a pasar: $que", e)
        }
    }

    private fun hay(texto: String): Boolean = compose.onAllNodesWithText(texto, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun hayTag(tag: String): Boolean = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    /** Algo en pantalla se anuncia así a quien usa un lector de pantalla (los globos de las pestañas, por ejemplo). */
    private fun seAnuncia(texto: String): Boolean = compose.onAllNodes(hasContentDescription(texto, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /** De la bienvenida a estar conectado y dentro de #general. */
    private fun entrar() {
        espera("la bienvenida") { hayTag("empezar") }
        compose.onNodeWithTag("apodo").performTextInput("rogelio")
        compose.onNodeWithTag("empezar").performClick()
        espera("la conexión") { app.engine.networks.value.firstOrNull()?.state == ConnState.CONNECTED }
        espera("el canal en la lista") { hay("#general") }
        espera("la gente del canal") { app.engine.buffer(general).value?.users?.size == 5 }
    }

    /** Cierra la hoja que haya abierta, como al arrastrarla hacia abajo. */
    private fun cerrarHoja() {
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).performSemanticsAction(SemanticsActions.Dismiss)
    }

    /** El botón «atrás» del móvil. */
    private fun atras() {
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    }

    /** El texto aparece dentro de la conversación abierta (no en la lista de chats). */
    private fun enChat(texto: String): Boolean =
        compose.onAllNodes(hasText(texto, substring = true) and hasAnyAncestor(hasTestTag("mensajes"))).fetchSemanticsNodes().isNotEmpty()

    /**
     * Cambia de pestaña sin tocar la pantalla: en estas pruebas la onda que deja una pulsación no llega a
     * apagarse y saldría en las capturas. (Pulsar las pestañas de verdad se prueba en la otra prueba.)
     */
    private fun pestana(tag: String) {
        compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun captura(nombre: String) {
        compose.waitForIdle()
        captureScreenRoboImage("build/capturas/app-$nombre.png")
    }

    @Test
    fun `lo primero es elegir apodo y red`() {
        val undernet = Catalog.networks.first { it.name == "Undernet" }

        // 1. Al estrenar la app: el apodo, las redes a la vista (la de casa ya marcada) y el botón de conectar,
        //    apagado mientras no haya apodo.
        espera("la primera pantalla") { hayTag("empezar") && hay("Elige una red") }
        assertTrue(hay("RogerNet") && hay("ChatZona") && hay("Chateamos") && hay("IRC-Hispano / Chat Hispano") && hay("Libera.Chat"))
        compose.onNodeWithTag("red-irc.rogertp.es").assertIsSelected()
        compose.onNodeWithTag("empezar").assertIsNotEnabled()
        assertTrue(hay("Escribe tu apodo para poder conectar."))
        captura("16-primera-pantalla")

        // 2. Con el apodo escrito, abajo se lee a dónde se va a entrar; al tocar otra red, cambia.
        compose.onNodeWithTag("apodo").performTextInput("EpOs")
        espera("el resumen") { hay("Entrarás en RogerNet como EpOs.") }
        compose.onNodeWithTag("empezar").assertIsEnabled()
        compose.onNodeWithTag("red-irc.chatzona.org").performClick()
        espera("el resumen con la otra red") { hay("Entrarás en ChatZona como EpOs (conexión sin cifrar).") }
        compose.onNodeWithTag("red-irc.chatzona.org").assertIsSelected()
        compose.onNodeWithTag("red-irc.rogertp.es").assertIsNotSelected()

        // 3. El resto del catálogo está a un toque: la que se elija queda arriba, marcada.
        compose.onNodeWithTag("todas-las-redes").performScrollTo().performClick()
        espera("la lista completa") { hay("Buscar por nombre o idioma") }
        compose.onNodeWithText("Buscar por nombre o idioma").performTextInput("undernet")
        espera("la búsqueda") { hay(undernet.lang) }
        compose.onNodeWithText("Undernet").performClick()
        espera("de vuelta, con la red elegida") { hay("Entrarás en Undernet como EpOs (conexión sin cifrar).") && !hay("Buscar por nombre o idioma") }
        compose.onNodeWithTag("red-" + undernet.host).assertIsSelected()
        compose.onNodeWithTag("red-irc.chatzona.org").assertIsNotSelected()

        // 4. O se escribe la dirección de un servidor: queda en la lista, marcada, y se puede volver a las otras.
        compose.onNodeWithTag("otra-red").performScrollTo().performClick()
        espera("los datos de la red") { hay("Dirección del servidor") }
        compose.onNodeWithText("Dirección del servidor").performTextInput("irc.micasa.example")
        compose.onNodeWithText("Guardar").performClick()
        espera("de vuelta, con la red escrita") { hay("Entrarás en irc.micasa.example como EpOs.") }
        compose.onNodeWithTag("red-escrita").assertIsSelected()
        captura("17-red-escrita")
        compose.onNodeWithTag("red-" + undernet.host).performClick()
        espera("otra vez la del catálogo") { hay("Entrarás en Undernet como EpOs (conexión sin cifrar).") }
        compose.onNodeWithTag("red-escrita").assertIsNotSelected()

        // 5. Conectar: se entra en la red elegida, con ese apodo, y es la única que queda guardada.
        compose.onNodeWithTag("empezar").performClick()
        espera("la conexión") { app.engine.networks.value.singleOrNull()?.let { it.state == ConnState.CONNECTED && it.name == "Undernet" && it.nick == "EpOs" } == true }
        assertEquals("EpOs", app.engine.config.value.settings.nick)
        assertEquals(listOf(undernet.host), app.engine.config.value.networks.map { it.host })
        espera("los canales, vacíos todavía") { hayTag("canales-vacio") && !hayTag("empezar") }
    }

    @Test
    fun `de la bienvenida a chatear en un canal`() {
        // 1 y 2. Bienvenida: un apodo y a chatear. Conecta y entra sola en #general.
        entrar()
        captura("1-canales")

        // 3. Alguien habla antes de abrir el canal: queda como no leído en la lista.
        val servidor = ircd.session()
        servidor.send(":ana!a@casa PRIVMSG #general :¡hola a todos!")
        espera("el mensaje en la lista") { hay("¡hola a todos!") }
        assertEquals(1, app.engine.chats.value.single().unread)

        // 4. Se abre el canal: se ve la conversación y deja de haber pendientes.
        compose.onNodeWithText("#general").performClick()
        espera("la conversación") { compose.onAllNodes(hasTestTag("escribir")).fetchSemanticsNodes().isNotEmpty() }
        espera("leído") { app.engine.chats.value.single().unread == 0 }
        espera("el mensaje dentro del canal") { enChat("¡hola a todos!") }

        // 5. Se escribe y se envía: sale en pantalla y llega al servidor.
        compose.onNodeWithTag("escribir").performTextInput("buenas, soy nuevo por aquí")
        compose.onNodeWithTag("enviar").performClick()
        ircd.expect("el mensaje enviado") { it == "PRIVMSG #general :buenas, soy nuevo por aquí" }
        espera("mi mensaje en pantalla") { enChat("buenas, soy nuevo por aquí") }
        servidor.send(":pepe!p@casa PRIVMSG #general :bienvenido, rogelio")
        espera("la respuesta") { enChat("bienvenido, rogelio") }
        captura("2-canal")

        // 6. Vuelta a la lista: el último mensaje, sin pendientes (se estaba viendo).
        compose.onNodeWithContentDescription("Volver").performClick()
        espera("la lista de canales") { hayTag("canales") }
        assertEquals(0, app.engine.chats.value.single().unread)

        // 7. Con el canal cerrado te mencionan y te escriben por privado: avisos del sistema, y cada pestaña
        // dice lo suyo (te han nombrado en un canal; tienes un privado sin leer).
        servidor.send(":ana!a@casa PRIVMSG #general :rogelio, ¿de dónde eres?")
        servidor.send(":Marta!m@casa PRIVMSG rogelio :hola, ¿hablamos por aquí?")
        espera("la mención en la pestaña de canales") { seAnuncia("Canales, te han nombrado 1 vez") }
        espera("el privado en la pestaña de privados") { seAnuncia("Privados, 1 mensaje privado sin leer") }
        espera("los avisos") { avisos().size == 2 }
        captura("3-canales-pendientes")
        assertEquals(1, app.engine.chats.value.first { it.id == general }.mentions)
        // El privado no se mezcla con los canales: está en su pestaña.
        assertFalse(hay("Marta"))
        pestana("tab-privates")
        espera("el privado en su lista") { hayTag("privados") && hay("Marta") && hay("¿hablamos por aquí?") }
        assertFalse(hay("#general"))
        captura("3a-privados")
        pestana("tab-channels")
        espera("los canales otra vez") { hayTag("canales") && hay("#general") }

        // 8. Al volver al canal, una raya separa lo que ya se había leído de lo nuevo; y los avisos se retiran.
        compose.onNodeWithText("#general").performClick()
        espera("la mención dentro del canal") { enChat("¿de dónde eres?") }
        espera("la raya de mensajes nuevos") { hay("Mensajes nuevos") }
        espera("el aviso del canal retirado") { avisos().size == 1 }
        captura("3b-canal-con-nuevos")
        compose.onNodeWithContentDescription("Volver").performClick()
        espera("la lista de canales otra vez") { hayTag("canales") }
        // Leída la mención, la pestaña deja de avisar; el privado sigue pendiente.
        espera("la pestaña de canales sin globo") { !seAnuncia("Canales, te han nombrado 1 vez") }
        assertTrue(seAnuncia("Privados, 1 mensaje privado sin leer"))

        // 9. Explorar: la lista de canales de la red.
        pestana("tab-explore")
        espera("la lista de canales") { hay("#musica") }
        captura("4-explorar")

        // 10. Yo: ajustes.
        pestana("tab-me")
        espera("los ajustes") { hay("rogelio") }
        captura("5-yo")
    }

    private fun avisos() = shadowOf(app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).allNotifications
        .filter { it.channelId == "mensajes" }

    @Test
    fun `al volver a abrir la app sigue todo donde estaba`() {
        espera("la bienvenida") { hayTag("empezar") }
        compose.onNodeWithTag("apodo").performTextInput("rogelio")
        compose.onNodeWithTag("empezar").performClick()
        espera("el canal en la lista") { hay("#general") }
        assertTrue(app.engine.config.value.onboarded)
        // Se recrea la pantalla (como al girar el móvil o volver tras mucho rato): sigue en los chats, sin bienvenida.
        compose.activityRule.scenario.recreate()
        espera("los chats tras recrear") { hay("#general") }
        assertTrue(!hayTag("empezar"))
        // Las pestañas, pulsándolas: privados, explorar, yo y de vuelta a los canales.
        compose.onNodeWithTag("tab-privates").performClick()
        espera("los privados, todavía ninguno") { hay("Aún no tienes privados") }
        compose.onNodeWithTag("tab-explore").performClick()
        espera("la lista de canales") { hay("#musica") }
        compose.onNodeWithTag("tab-me").performClick()
        espera("los ajustes") { hay("Apariencia") }
        // Los interruptores se anuncian como tales (encendido o apagado) a quien usa un lector de pantalla.
        compose.onNode(isToggleable() and hasText("Estoy ausente", substring = true)).assertIsOff()
        compose.onNodeWithTag("tab-channels").performClick()
        espera("los canales otra vez") { hayTag("canales") }
        // Desde otra pestaña, el botón «atrás» del móvil lleva a Canales antes de salir de la app.
        compose.onNodeWithTag("tab-me").performClick()
        espera("los ajustes otra vez") { hay("Apariencia") }
        atras()
        espera("los canales con «atrás»") { hayTag("canales") }
    }

    @Test
    fun `canales y privados cada uno en su sitio`() {
        entrar()
        val servidor = ircd.session()

        // 1. Entrar en otro canal escribiendo su nombre, aunque se olvide la almohadilla.
        compose.onNodeWithTag("nuevo").performClick()
        espera("la hoja para entrar en un canal") { hayTag("destino") }
        compose.onNodeWithTag("destino").performTextInput("musica")
        compose.onNodeWithTag("ir").performClick()
        ircd.expect("la entrada en #musica") { it == "JOIN #musica" }
        espera("el canal nuevo abierto") { hayTag("escribir") && hay("#musica") }
        compose.onNodeWithContentDescription("Volver").performClick()
        espera("los dos canales en la lista") { hayTag("canales") && hay("#general") && hay("#musica") }

        // 2. Privados empieza vacío y desde ahí mismo se puede escribir a alguien.
        compose.onNodeWithTag("tab-privates").performClick()
        espera("los privados, todavía ninguno") { hayTag("privados-vacio") }
        captura("6-privados-vacio")
        compose.onNodeWithText("Escribir a alguien").performClick()
        espera("la hoja de nuevo privado") { hayTag("destino") }
        compose.onNodeWithTag("destino").performTextInput("marta")
        compose.onNodeWithTag("ir").performClick()
        espera("el privado abierto") { hayTag("escribir") }
        compose.onNodeWithTag("escribir").performTextInput("hola, Marta")
        compose.onNodeWithTag("enviar").performClick()
        ircd.expect("el privado enviado") { it == "PRIVMSG marta :hola, Marta" }
        compose.onNodeWithContentDescription("Volver").performClick()
        espera("el privado en su lista") { hayTag("privados") && hay("marta") }
        assertFalse(hay("#general"))

        // 3. Estando en Canales escribe otra persona: lo dice la pestaña de privados y salta un aviso.
        compose.onNodeWithTag("tab-channels").performClick()
        espera("los canales") { hayTag("canales") }
        servidor.send(":Luis!l@casa PRIVMSG rogelio :¿estás por ahí?")
        espera("el globo en la pestaña de privados") { seAnuncia("Privados, 1 mensaje privado sin leer") }
        espera("el aviso") { avisos().size == 1 }

        // 4. Al tocar el aviso se abre ese privado y, al volver, se está en Privados (no en Canales).
        val abrir = shadowOf(avisos().single().contentIntent).savedIntent
        compose.activityRule.scenario.onActivity {
            val original = it.intent
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, abrir)
            // Las pruebas siguen la pista de la pantalla por el intent con el que se abrió: se deja como estaba,
            // o al terminar se quedarían esperando para siempre a que se cierre.
            it.intent = original
        }
        espera("el privado de Luis abierto") { enChat("¿estás por ahí?") }
        atras()
        espera("de vuelta en Privados") { hayTag("privados") && hay("Luis") && hay("marta") }
        espera("sin pendientes") { !seAnuncia("Privados, 1 mensaje privado sin leer") }
        atras()
        espera("y de ahí a Canales") { hayTag("canales") }
    }

    @Test
    fun `tu perfil - identidad, apodo de repuesto y reconectar`() {
        entrar()

        // 1. Se llega tocando tu círculo en «Yo».
        compose.onNodeWithTag("tab-me").performClick()
        espera("la pestaña Yo") { hayTag("perfil") }
        compose.onNodeWithTag("perfil").performClick()
        espera("la pantalla del perfil") { hay("Tu perfil") && hayTag("fila-ident") }
        captura("7-perfil")

        // 2. Apodo alternativo: no puede ser el mismo que el apodo, y los espacios no valen.
        compose.onNodeWithTag("fila-alternativo").performClick()
        espera("el diálogo del apodo alternativo") { hayTag("campo") }
        compose.onNodeWithTag("campo").performTextReplacement("Rogelio")
        espera("el aviso de que es el mismo") { hay("Tiene que ser distinto de tu apodo") }
        compose.onNodeWithTag("guardar").assertIsNotEnabled()
        compose.onNodeWithTag("campo").performTextReplacement("roge lio")
        compose.onNodeWithTag("campo").assertTextContains("roge_lio")
        compose.onNodeWithTag("guardar").performClick()
        espera("el apodo alternativo guardado") { app.engine.config.value.settings.altNick == "roge_lio" && hay("roge_lio") }

        // 3. Ident: se limpia lo que el servidor no admite, y como solo viaja al conectar se ofrece reconectar.
        compose.onNodeWithTag("fila-ident").performClick()
        espera("el diálogo del ident") { hayTag("campo") }
        compose.onNodeWithTag("campo").performTextReplacement("José.98")
        compose.onNodeWithTag("campo").assertTextContains("Jose.98")
        captura("8-perfil-ident")
        compose.onNodeWithTag("guardar").performClick()
        espera("el aviso de reconectar") { hayTag("reconectar") }
        assertEquals("Jose.98", app.engine.config.value.settings.username)
        captura("9-perfil-reconectar")
        compose.onNodeWithText("Reconectar ahora").performClick()
        ircd.expect("la despedida") { it.startsWith("QUIT") }
        ircd.expect("el ident nuevo al volver a conectar") { it.startsWith("USER Jose.98 ") }
        espera("conectado otra vez") { app.engine.networks.value.firstOrNull()?.state == ConnState.CONNECTED }
        espera("dentro del canal otra vez") { app.engine.buffer(general).value?.joined == true }
        espera("el aviso de reconectar retirado") { !hayTag("reconectar") }
        val servidor = ircd.session()

        // 4. Apodo: se cambia en el momento.
        compose.onNodeWithTag("fila-apodo").performClick()
        espera("el diálogo del apodo") { hayTag("campo") }
        compose.onNodeWithTag("campo").performTextReplacement("epos")
        compose.onNodeWithTag("guardar").performClick()
        ircd.expect("el cambio de apodo") { it == "NICK epos" }
        espera("el apodo nuevo") { app.engine.networks.value.first().nick == "epos" && hay("epos") }

        // 5. Si el que quieres está ocupado, lo dice; y lo coge sola en cuanto queda libre.
        ircd.taken += "zoe"
        compose.onNodeWithTag("fila-apodo").performClick()
        espera("el diálogo del apodo otra vez") { hayTag("campo") }
        compose.onNodeWithTag("campo").performTextReplacement("zoe")
        compose.onNodeWithTag("guardar").performClick()
        ircd.expect("el intento de cambio") { it == "NICK zoe" }
        espera("el aviso de apodo ocupado") { hay("está ocupado") }
        captura("10-perfil-apodo-ocupado")
        assertEquals("epos", app.engine.networks.value.first().nick)
        ircd.taken.clear()
        servidor.send(":zoe!z@casa QUIT :hasta luego")
        ircd.expect("la recuperación del apodo") { it == "NICK zoe" }
        espera("el apodo recuperado") { app.engine.networks.value.first().nick == "zoe" && !hay("está ocupado") }

        // 6. De vuelta en «Yo» con el apodo nuevo.
        compose.onNodeWithContentDescription("Volver").performClick()
        espera("de vuelta en Yo") { hayTag("perfil") && hay("zoe") }
    }

    @Test
    fun `cambiar de red como en mIRC y volver a la anterior`() {
        entrar()
        val hispano = "IRC-Hispano / Chat Hispano"
        fun red(id: String) = app.engine.networks.value.first { it.id == id }
        fun otra() = app.engine.networks.value.first { it.id != "rogernet" }

        // 1. Desde tu círculo: «Tu perfil» → «Cambiar de red» abre la lista de redes conocidas.
        compose.onNodeWithTag("tab-me").performClick()
        espera("la pestaña Yo") { hayTag("perfil") }
        compose.onNodeWithTag("perfil").performClick()
        espera("la pantalla del perfil") { hay("Tu perfil") && hay("Cambiar de red") }
        compose.onNodeWithTag("anadir-red").performScrollTo().performClick()
        espera("la lista de redes") { hay("Elige una red") && hay("Libera.Chat") }

        // 2. Se busca por nombre y se toca: sale de la red en la que estaba y entra en la elegida.
        compose.onNodeWithText("Buscar por nombre o idioma").performTextInput("hispano")
        espera("la búsqueda") { hay(hispano) && !hay("Libera.Chat") }
        captura("11-elegir-red")
        compose.onNodeWithText(hispano).performClick()
        ircd.expect("la despedida de la red anterior") { it.startsWith("QUIT") }
        espera("solo la red nueva en marcha") {
            app.engine.networks.value.size == 2 && red("rogernet").let { !it.wanted && it.aside && it.state == ConnState.DISCONNECTED } && otra().state == ConnState.CONNECTED
        }
        // Cae en Canales, ya sin los de la red anterior, y cuenta qué ha sido de ella.
        espera("los canales de la red nueva: ninguno todavía") { hayTag("canales-vacio") && !hay("#general") }
        espera("el aviso del cambio") { hay("Has cambiado a $hispano. RogerNet sigue guardada en tus redes.") }
        captura("12-red-cambiada")
        espera("el aviso retirado", 15000) { !hay("Has cambiado a") }

        // 3. La anterior sigue en «Redes», desconectada. Al tocarla: volver a ella, o estar en las dos.
        compose.onNodeWithTag("tab-me").performClick()
        espera("las dos redes en Yo") { hay("RogerNet") && hay(hispano) && hay("Desconectada") }
        compose.onNodeWithText("RogerNet").performScrollTo().performClick()
        espera("la ficha de la red que se dejó") { hay("Cambiar a esta red") && hay("Conectar sin salir de $hispano") }
        captura("13-volver-a-la-red")
        compose.onNodeWithText("Cambiar a esta red").performClick()
        ircd.expect("la despedida de la otra") { it.startsWith("QUIT") }
        espera("de vuelta en la primera, con su canal") { hayTag("canales") && hay("#general") && app.engine.buffer(general).value?.joined == true }
        assertTrue(otra().let { it.aside && !it.wanted })
        espera("el aviso retirado", 15000) { !hay("Has cambiado a") }

        // 4. «Conectar sin salir de…»: las dos a la vez.
        compose.onNodeWithTag("tab-me").performClick()
        espera("las redes en Yo") { hay(hispano) }
        compose.onNodeWithText(hispano).performScrollTo().performClick()
        espera("la ficha de la otra red") { hay("Conectar sin salir de RogerNet") }
        compose.onNodeWithText("Conectar sin salir de RogerNet").performClick()
        espera("las dos en marcha y a la vista") { app.engine.networks.value.all { it.state == ConnState.CONNECTED && !it.aside } }
        assertEquals(2, ircd.sessions.count { it.welcomed })

        // 5. Y para quitar una del todo, «Eliminar esta red»: pregunta antes y se despide del servidor.
        espera("la ficha, ya conectada") { hay("Eliminar esta red") && hay("Desconectar") }
        compose.onNodeWithText("Eliminar esta red").performClick()
        espera("la pregunta antes de eliminar") { hay("¿Eliminar $hispano?") }
        compose.onNodeWithText("Eliminar").performClick()
        ircd.expect("la despedida de la red eliminada") { it.startsWith("QUIT") }
        espera("solo queda la primera") { app.engine.config.value.networks.map { it.name } == listOf("RogerNet") && !hay(hispano) }
        assertEquals(ConnState.CONNECTED, app.engine.networks.value.single().state)
    }

    @Test
    fun `desconectar se queda desconectado hasta pulsar conectar`() {
        entrar()
        fun red() = app.engine.networks.value.single()

        // 1. «Yo» → la red → «Desconectar»: se despide, y la ficha avisa de que seguirá así.
        compose.onNodeWithTag("tab-me").performClick()
        espera("la pestaña Yo") { hayTag("perfil") && hay("RogerNet") }
        compose.onNodeWithText("RogerNet").performScrollTo().performClick()
        espera("la ficha de la red") { hay("Desconectar") }
        compose.onNodeWithText("Desconectar").performClick()
        ircd.expect("la despedida") { it.startsWith("QUIT") }
        espera("la ficha, ya desconectada") { hay("Seguirá así hasta que la conectes tú.") && hay("Conectar") }
        captura("14-red-desconectada")
        cerrarHoja()
        espera("la ficha cerrada") { !hay("Seguirá así hasta que la conectes tú.") }

        // 2. En Canales lo dice sin alarmas y con el botón para volver; los chats siguen ahí para leerlos.
        compose.onNodeWithTag("tab-channels").performClick()
        espera("el aviso de que está desconectado") { hay("Estás desconectado de RogerNet") && hay("#general") }
        captura("15-canales-desconectado")

        // 3. No vuelve a conectar sola: ni al volver a la app, ni al recuperar internet…
        val conexiones = ircd.accepted.get()
        compose.activityRule.scenario.recreate()
        app.engine.resume()
        app.engine.networkChanged(true)
        espera("los canales tras volver") { hay("Estás desconectado de RogerNet") }
        // …ni cuando Android cierra la app del todo y se abre de nuevo: otro motor que lee lo guardado en el móvil.
        val guardado = FileStorage(File(app.filesDir, "onda"))
        espera("guardado en el móvil") { guardado.read("estado.json")?.contains("\"off\":[\"rogernet\"]") == true }
        val otro = ChatEngine(guardado, app.transportsForTest())
        try {
            otro.start()
            espera("lo guardado, leído por el otro motor") { otro.loaded.value }
            Thread.sleep(400)
            assertEquals(ConnState.DISCONNECTED, otro.networks.value.single().state)
            assertFalse(otro.networks.value.single().wanted)
        } finally {
            otro.shutdown()
        }
        assertEquals(conexiones, ircd.accepted.get())
        assertEquals(ConnState.DISCONNECTED, red().state)

        // 4. «Conectar» en el aviso: vuelve a entrar en la red y en su canal.
        compose.onNodeWithText("Conectar").performClick()
        espera("conectado otra vez") { red().state == ConnState.CONNECTED && app.engine.buffer(general).value?.joined == true }
        espera("sin el aviso") { !hay("Estás desconectado de RogerNet") }
    }
}
