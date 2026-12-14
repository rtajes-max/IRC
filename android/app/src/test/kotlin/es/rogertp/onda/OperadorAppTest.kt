package es.rogertp.onda

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import es.rogertp.onda.core.cert.Certs
import es.rogertp.onda.core.engine.ChatEngine
import es.rogertp.onda.core.engine.FakeIrcd
import es.rogertp.onda.core.engine.FileStorage
import es.rogertp.onda.core.model.BufferId
import es.rogertp.onda.core.model.ConnState
import es.rogertp.onda.core.net.SocketTransports
import es.rogertp.onda.core.net.TransportFactory
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * La app de verdad contra un servidor de mentira que habla cifrado y pide al cliente su certificado, como los
 * servidores de IRC. Lo que decida la app (cifrar, qué certificado presentar) se respeta: solo cambia adónde llama.
 */
class PruebaAppCifrada : OndaApp() {
    override fun onCreate() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        ircd = FakeIrcd(tls = true)
        super.onCreate()
    }

    override fun transports(): TransportFactory = TransportFactory { _, _, tls, _, timeout, identity ->
        // El certificado del servidor de pruebas es de usar y tirar: no se comprueba.
        SocketTransports.open("127.0.0.1", ircd.port, tls, true, timeout, identity)
    }

    fun transportsForTest(): TransportFactory = transports()

    companion object {
        lateinit var ircd: FakeIrcd
    }
}

/**
 * El recorrido de un operador de red por la app real (pantallas + motor + conexión cifrada): crear su certificado
 * en los datos de la red, dar su huella al servidor, y que al conectar se le reconozca como operador.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PruebaAppCifrada::class, qualifiers = "es-rES-w384dp-h832dp-xhdpi")
class OperadorAppTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val app: PruebaAppCifrada get() = ApplicationProvider.getApplicationContext()
    private val ircd: FakeIrcd get() = PruebaAppCifrada.ircd
    private val general = BufferId("rogernet", "#general")

    @After
    fun cerrar() {
        app.engine.shutdown()
        ircd.close()
    }

    private fun espera(que: String, ms: Long = 10000, condicion: () -> Boolean) {
        try {
            compose.waitUntil(ms) { condicion() }
        } catch (e: Throwable) {
            captureScreenRoboImage("build/capturas/fallo-operador.png")
            throw AssertionError("No ha llegado a pasar: $que", e)
        }
    }

    private fun hay(texto: String): Boolean = compose.onAllNodesWithText(texto, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun hayTag(tag: String): Boolean = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun red() = app.engine.networks.value.single()

    private fun captura(nombre: String) {
        compose.waitForIdle()
        captureScreenRoboImage("build/capturas/app-$nombre.png")
    }

    /** De la bienvenida a estar conectado y dentro de #general. */
    private fun entrar() {
        espera("la bienvenida") { hayTag("empezar") }
        compose.onNodeWithTag("apodo").performTextInput("rogelio")
        compose.onNodeWithTag("empezar").performClick()
        espera("la conexión") { app.engine.networks.value.firstOrNull()?.state == ConnState.CONNECTED }
        espera("el canal en la lista") { hay("#general") }
        espera("dentro del canal") { app.engine.buffer(general).value?.joined == true }
    }

    /** «Yo» → la red: se abre su ficha. */
    private fun abrirFicha() {
        compose.onNodeWithTag("tab-me").performClick()
        espera("la pestaña Yo") { hayTag("perfil") && hay("RogerNet") }
        compose.onNodeWithText("RogerNet").performScrollTo().performClick()
        espera("la ficha de la red") { hay("Mensajes del servidor") && hay("Cambiar los datos de la red") }
    }

    @Test
    fun `de crear el certificado a ser operador de la red`() {
        entrar()
        // Sin tocar nada, la app no presenta ningún certificado ni ofrece nada de operadores.
        assertNull(ircd.sessions.single { it.welcomed }.certfp)
        abrirFicha()
        assertFalse(hay("Pedir el estado de operador"))
        assertFalse(hay("Dejar el estado de operador"))
        assertFalse(hay("Dar de alta mi certificado"))

        // 1. En los datos de la red, «Certificado y operador de red» → «Crear uno».
        compose.onNodeWithText("Cambiar los datos de la red").performClick()
        espera("los datos de la red") { hay("Datos de la red") && hayTag("cert-seccion") }
        compose.onNodeWithTag("cert-seccion").performScrollTo().performClick()
        espera("la sección abierta") { hayTag("cert-crear") }
        compose.onNodeWithTag("cert-crear").performScrollTo().performClick()
        espera("el certificado creado") { hayTag("cert-huella") && app.engine.certs.certs.value.size == 1 }
        val huella = app.engine.certs.certs.value.single().fp
        val enPantalla = compose.onNodeWithTag("cert-huella").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text }.replace("\n", "")
        assertEquals(huella, enPantalla)

        // 2. Quien administra el servidor da de alta esa huella para el operador «jefe».
        ircd.opers["jefe"] = FakeIrcd.Oper(certfp = huella)

        // 3. El nombre de operador (pedirlo al conectar ya viene marcado) y guardar.
        compose.onNodeWithTag("oper-nombre").performScrollTo().performTextInput("jefe")
        espera("el interruptor de pedirlo al conectar") { hay("Pedir el estado de operador al conectar") }
        compose.onNodeWithText("Pedir el estado de operador al conectar").performScrollTo().assertIsOn()
        captura("18-red-certificado")
        compose.onNodeWithTag("guardar-red").performScrollTo().performClick()

        // 4. Con un certificado nuevo, la app reconecta presentándolo, y pide el estado de operador ella sola.
        espera("la conexión nueva, con el certificado") { ircd.sessions.any { it.welcomed && it.certfp == huella } }
        ircd.expect("la petición de operador") { it == "OPER jefe" || it.startsWith("OPER jefe ") }
        espera("operador de la red") { red().state == ConnState.CONNECTED && red().oper }
        espera("de vuelta en Yo, que lo dice") { hayTag("perfil") && hay("Conectado como rogelio · operador de red") }
        captura("19-red-operador")

        // 5. En la ficha de la red se puede dejar…
        compose.onNodeWithText("RogerNet").performScrollTo().performClick()
        espera("la ficha de un operador") { hay("Dejar el estado de operador") }
        assertFalse(hay("Pedir el estado de operador"))
        captura("20-ficha-operador")
        compose.onNodeWithText("Dejar el estado de operador").performClick()
        ircd.expect("la renuncia") { it == "MODE rogelio -o" }
        espera("el aviso de que ya no lo es") { hay(ChatEngine.OPER_GONE) && !red().oper }
        espera("sin la ficha y sin la coletilla") { !hay("Mensajes del servidor") && !hay("operador de red") }
        espera("el aviso retirado", 15000) { !hay(ChatEngine.OPER_GONE) }

        // 6. …y volver a pedir, sin escribir nada: el certificado ya lo dice todo.
        compose.onNodeWithText("RogerNet").performScrollTo().performClick()
        espera("la ficha de quien puede serlo") { hay("Pedir el estado de operador") }
        assertFalse(hay("Dejar el estado de operador"))
        compose.onNodeWithText("Pedir el estado de operador").performClick()
        ircd.expect("la petición a mano") { it == "OPER jefe" || it.startsWith("OPER jefe ") }
        espera("el aviso de que ya lo es") { hay(ChatEngine.OPER_GRANTED) && red().oper }
        espera("la coletilla otra vez") { hay("Conectado como rogelio · operador de red") }

        // 7. Queda guardado en el móvil: otro motor (la app al abrirse de nuevo) conecta con el mismo certificado.
        val guardado = FileStorage(File(app.filesDir, "onda"))
        espera("guardado en el móvil") { guardado.read("certificados.json")?.contains(huella) == true && guardado.read("config.json")?.contains(huella) == true }
        app.engine.shutdown()
        val conexiones = ircd.accepted.get()
        val otro = ChatEngine(guardado, app.transportsForTest())
        try {
            otro.start()
            espera("el otro motor, conectado y operador") { otro.networks.value.singleOrNull()?.let { it.state == ConnState.CONNECTED && it.oper } == true }
            assertEquals(conexiones + 1, ircd.accepted.get())
            assertEquals(huella, ircd.sessions.last { it.welcomed }.certfp)
            assertEquals(huella, Certs.details(otro.certs.identity(huella)!!.cert).fingerprint)
        } finally {
            otro.shutdown()
        }
    }

    @Test
    fun `si el servidor no reconoce el certificado se dice y no se insiste`() {
        entrar()
        abrirFicha()
        compose.onNodeWithText("Cambiar los datos de la red").performClick()
        espera("los datos de la red") { hayTag("cert-seccion") }
        compose.onNodeWithTag("cert-seccion").performScrollTo().performClick()
        espera("la sección abierta") { hayTag("cert-crear") }
        compose.onNodeWithTag("cert-crear").performScrollTo().performClick()
        espera("el certificado creado") { hayTag("cert-huella") && app.engine.certs.certs.value.size == 1 }
        val huella = app.engine.certs.certs.value.single().fp
        // El servidor conoce al operador «jefe», pero con otra huella.
        ircd.opers["jefe"] = FakeIrcd.Oper(certfp = "0".repeat(64))
        compose.onNodeWithTag("oper-nombre").performScrollTo().performTextInput("jefe")
        compose.onNodeWithTag("guardar-red").performScrollTo().performClick()

        espera("la conexión nueva, con el certificado") { ircd.sessions.any { it.welcomed && it.certfp == huella } }
        ircd.expect("la petición de operador") { it.startsWith("OPER jefe") }
        espera("el aviso de que no") { hay(ChatEngine.OPER_DENIED) }
        assertFalse(red().oper)
        assertEquals(ConnState.CONNECTED, red().state)
        // Sigue conectado como cualquiera, y en la ficha se puede volver a pedir cuando esté arreglado.
        espera("el aviso retirado", 15000) { !hay(ChatEngine.OPER_DENIED) }
        compose.onNodeWithText("RogerNet").performScrollTo().performClick()
        espera("la ficha") { hay("Pedir el estado de operador") }
        ircd.opers["jefe"] = FakeIrcd.Oper(certfp = huella)
        compose.onNodeWithText("Pedir el estado de operador").performClick()
        espera("ahora sí") { red().oper && hay(ChatEngine.OPER_GRANTED) }
    }
}
