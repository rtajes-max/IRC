package es.rogertp.onda

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import es.rogertp.onda.core.model.BufferId
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** La app real en una tableta apaisada: la lista de chats y la conversación a la vez. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PruebaApp::class, qualifiers = "es-rES-w1280dp-h800dp-land-mdpi")
class TabletaTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val app: PruebaApp get() = ApplicationProvider.getApplicationContext()
    private val general = BufferId("rogernet", "#general")

    @After
    fun cerrar() {
        app.engine.shutdown()
        PruebaApp.ircd.close()
    }

    private fun espera(que: String, condicion: () -> Boolean) {
        try {
            compose.waitUntil(8000) { condicion() }
        } catch (e: Throwable) {
            captureScreenRoboImage("build/capturas/fallo-tableta.png")
            throw AssertionError("No ha llegado a pasar: $que", e)
        }
    }

    private fun hay(texto: String): Boolean = compose.onAllNodesWithText(texto, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `lista y conversacion a la vez`() {
        espera("la bienvenida") { hay("Empezar a chatear") }
        compose.waitForIdle()
        captureScreenRoboImage("build/capturas/tableta-0-bienvenida.png")
        compose.onNodeWithTag("apodo").performTextInput("rogelio")
        compose.onNodeWithTag("empezar").performClick()
        espera("el canal en la lista") { hay("#general") }
        espera("la gente del canal") { app.engine.buffer(general).value?.users?.size == 5 }
        espera("el hueco de la conversación") { hay("Elige un chat") }
        compose.waitForIdle()
        captureScreenRoboImage("build/capturas/tableta-1-sin-chat.png")

        val servidor = PruebaApp.ircd.session()
        compose.onNodeWithText("#general").performClick()
        espera("la conversación al lado") { compose.onAllNodes(hasTestTag("escribir")).fetchSemanticsNodes().isNotEmpty() }
        servidor.send(":ana!a@casa PRIVMSG #general :¿alguien para una partida esta noche?")
        servidor.send(":pepe!p@casa PRIVMSG #general :yo me apunto, rogelio ¿te vienes?")
        servidor.send(":Marta!m@casa PRIVMSG rogelio :oye, ¿tienes un momento?")
        espera("los mensajes") {
            compose.onAllNodes(hasText("¿te vienes?", substring = true) and hasAnyAncestor(hasTestTag("mensajes"))).fetchSemanticsNodes().isNotEmpty()
        }
        // El privado se anuncia en la barra lateral, en su pestaña.
        espera("el privado en la barra lateral") { compose.onAllNodes(hasContentDescription("Privados, 1 mensaje privado sin leer")).fetchSemanticsNodes().isNotEmpty() }
        // La lista sigue a la vista con el chat abierto marcado.
        espera("la lista a la vez") { compose.onAllNodes(hasTestTag("canales")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        captureScreenRoboImage("build/capturas/tableta-2-chat.png")

        // Privados en la lista de la izquierda, con la conversación que estaba abierta todavía al lado.
        compose.onNodeWithTag("tab-privates").performClick()
        espera("los privados") { compose.onAllNodes(hasTestTag("privados")).fetchSemanticsNodes().isNotEmpty() && hay("Marta") }
        espera("el canal sigue al lado") { compose.onAllNodes(hasTestTag("escribir")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        captureScreenRoboImage("build/capturas/tableta-3-privados.png")

        // El perfil se abre al lado, sin tapar los ajustes.
        compose.onNodeWithTag("tab-me").performClick()
        espera("la pestaña Yo") { compose.onAllNodes(hasTestTag("perfil")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("perfil").performClick()
        espera("el perfil al lado") { hay("Tu perfil") && hay("Apariencia") }
        compose.waitForIdle()
        captureScreenRoboImage("build/capturas/tableta-4-perfil.png")
    }
}
