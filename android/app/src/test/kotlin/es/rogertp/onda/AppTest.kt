package es.rogertp.onda

import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import es.rogertp.onda.core.engine.FakeIrcd
import es.rogertp.onda.core.model.BufferId
import es.rogertp.onda.core.model.ConnState
import es.rogertp.onda.core.net.SocketTransports
import es.rogertp.onda.core.net.TransportFactory
import org.junit.After
import org.junit.Assert.assertEquals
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

    override fun transports(): TransportFactory = TransportFactory { _, _, _, _, timeout ->
        SocketTransports.open("127.0.0.1", ircd.port, false, false, timeout)
    }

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
    fun `de la bienvenida a chatear en un canal`() {
        // 1. Bienvenida: un apodo y a chatear.
        espera("la bienvenida") { hay("Empezar a chatear") }
        compose.onNodeWithTag("apodo").performTextInput("rogelio")
        compose.onNodeWithTag("empezar").performClick()

        // 2. Conecta y entra sola en #general.
        espera("la conexión") { app.engine.networks.value.firstOrNull()?.state == ConnState.CONNECTED }
        espera("el canal en la lista") { hay("#general") }
        espera("la gente del canal") { app.engine.buffer(general).value?.users?.size == 5 }
        captura("1-chats")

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
        espera("la lista de chats") { compose.onAllNodes(hasTestTag("chats")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, app.engine.chats.value.single().unread)

        // 7. Con el canal cerrado te mencionan y te escriben por privado: aviso del sistema y chat nuevo.
        servidor.send(":ana!a@casa PRIVMSG #general :rogelio, ¿de dónde eres?")
        servidor.send(":Marta!m@casa PRIVMSG rogelio :hola, ¿hablamos por aquí?")
        espera("el privado en la lista") { hay("Marta") && hay("¿hablamos por aquí?") }
        espera("los avisos") { avisos().size == 2 }
        captura("3-chats-pendientes")
        assertEquals(1, app.engine.chats.value.first { it.id == general }.mentions)

        // 8. Al volver al canal, una raya separa lo que ya se había leído de lo nuevo; y los avisos se retiran.
        compose.onNodeWithText("#general").performClick()
        espera("la mención dentro del canal") { enChat("¿de dónde eres?") }
        espera("la raya de mensajes nuevos") { hay("Mensajes nuevos") }
        espera("el aviso del canal retirado") { avisos().size == 1 }
        captura("3b-canal-con-nuevos")
        compose.onNodeWithContentDescription("Volver").performClick()
        espera("la lista de chats otra vez") { compose.onAllNodes(hasTestTag("chats")).fetchSemanticsNodes().isNotEmpty() }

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
        espera("la bienvenida") { hay("Empezar a chatear") }
        compose.onNodeWithTag("apodo").performTextInput("rogelio")
        compose.onNodeWithTag("empezar").performClick()
        espera("el canal en la lista") { hay("#general") }
        assertTrue(app.engine.config.value.onboarded)
        // Se recrea la pantalla (como al girar el móvil o volver tras mucho rato): sigue en los chats, sin bienvenida.
        compose.activityRule.scenario.recreate()
        espera("los chats tras recrear") { hay("#general") }
        assertTrue(!hay("Empezar a chatear"))
        // Las pestañas, pulsándolas: explorar, yo y de vuelta a los chats.
        compose.onNodeWithTag("tab-explore").performClick()
        espera("la lista de canales") { hay("#musica") }
        compose.onNodeWithTag("tab-me").performClick()
        espera("los ajustes") { hay("Apariencia") }
        // Los interruptores se anuncian como tales (encendido o apagado) a quien usa un lector de pantalla.
        compose.onNode(isToggleable() and hasText("Estoy ausente", substring = true)).assertIsOff()
        compose.onNodeWithTag("tab-chats").performClick()
        espera("los chats otra vez") { compose.onAllNodes(hasTestTag("chats")).fetchSemanticsNodes().isNotEmpty() }
    }
}
