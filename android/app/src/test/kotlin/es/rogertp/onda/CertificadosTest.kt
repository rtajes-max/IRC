package es.rogertp.onda

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import es.rogertp.onda.core.cert.CertStore
import es.rogertp.onda.core.cert.Certs
import es.rogertp.onda.core.cert.SecretBox
import es.rogertp.onda.core.engine.MemoryStorage
import es.rogertp.onda.core.model.ConnState
import es.rogertp.onda.core.model.NetworkConfig
import es.rogertp.onda.core.model.NetworkStatus
import es.rogertp.onda.core.model.ThemeMode
import es.rogertp.onda.ui.home.HomeActions
import es.rogertp.onda.ui.home.NetworkSheet
import es.rogertp.onda.ui.network.CertTools
import es.rogertp.onda.ui.network.NetworkEditorScreen
import es.rogertp.onda.ui.theme.OndaTheme
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * La parte de «Certificado y operador de red» de los datos de una red, y lo que la ficha de la red ofrece a un
 * operador. Los archivos que «elige» el usuario los pone la prueba (aquí no hay selector de archivos).
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "es-rES-w384dp-h832dp-xhdpi")
class CertificadosTest {
    @get:Rule
    val compose = createComposeRule()

    /** El selector de archivos de mentira: devuelve al momento lo que la prueba haya dejado preparado. */
    private class Archivos : ActivityResultRegistryOwner {
        var elegidos: List<Uri> = emptyList()
        var destino: Uri? = null

        /** Lo que la app ha pedido cada vez (los tipos de archivo, o el nombre propuesto para guardar). */
        val pedido = ArrayList<Any?>()

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                pedido.add(input)
                when (contract) {
                    is ActivityResultContracts.OpenMultipleDocuments -> dispatchResult(requestCode, elegidos)
                    is ActivityResultContracts.CreateDocument -> dispatchResult(requestCode, destino)
                    else -> throw AssertionError("La app ha pedido algo que no se esperaba: $contract")
                }
            }
        }
    }

    /** Un almacén de claves del sistema que ya no abre lo que cifró (el móvil se restauró, por ejemplo). */
    private class CajaRota : SecretBox {
        override fun seal(plain: String): String = "sellado"
        override fun open(sealed: String): String? = null
    }

    private val contexto: Context get() = ApplicationProvider.getApplicationContext()
    private val archivos = Archivos()
    private var almacen = CertStore(MemoryStorage())
    private val borrados = ArrayList<String>()
    private var guardada: NetworkConfig? = null
    private val red = NetworkConfig(id = "rogernet", name = "RogerNet", host = "irc.rogertp.es")

    private fun editor(inicial: NetworkConfig? = red, usadoPor: List<String> = emptyList(), conCertificados: Boolean = true) {
        val herramientas = CertTools(almacen, remove = { borrados.add(it); almacen.remove(it) }, usedBy = { usadoPor })
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides archivos) {
                OndaTheme(ThemeMode.LIGHT) {
                    NetworkEditorScreen(inicial, emptyList(), onSave = { guardada = it }, onBack = {}, certs = if (conCertificados) herramientas else null)
                }
            }
        }
        compose.waitForIdle()
    }

    private fun espera(que: String, ms: Long = 10000, condicion: () -> Boolean) {
        try {
            compose.waitUntil(ms) { condicion() }
        } catch (e: Throwable) {
            captureScreenRoboImage("build/capturas/fallo-certificados.png")
            throw AssertionError("No ha llegado a pasar: $que", e)
        }
    }

    private fun hay(texto: String): Boolean = compose.onAllNodesWithText(texto, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun hayTag(tag: String): Boolean = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun abrirSeccion() {
        compose.onNodeWithTag("cert-seccion").performScrollTo().performClick()
        espera("la sección abierta") { hayTag("cert-crear") }
    }

    private fun pulsar(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun guardar() {
        compose.onNodeWithTag("guardar-red").performScrollTo().performClick()
        compose.waitForIdle()
    }

    /** La huella que se ve en pantalla, tal como la copiaría el usuario. */
    private fun huellaEnPantalla(): String =
        compose.onNodeWithTag("cert-huella").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text }.replace("\n", "")

    private fun archivo(nombre: String, contenido: ByteArray): Uri {
        val uri = Uri.parse("content://pruebas/$nombre")
        shadowOf(contexto.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(contenido) }
        return uri
    }

    private fun captura(nombre: String) {
        compose.waitForIdle()
        captureScreenRoboImage("build/capturas/$nombre.png")
    }

    @Test
    fun `la seccion va plegada y sin ella todo sigue como estaba`() {
        editor()
        assertTrue(hay("Certificado y operador de red"))
        assertFalse(hayTag("cert-crear"))
        assertFalse(hayTag("oper-nombre"))
        guardar()
        assertEquals(red, guardada)
    }

    @Test
    fun `al estrenar la app no se ofrece`() {
        editor(inicial = null, conCertificados = false)
        assertFalse(hay("Certificado y operador de red"))
    }

    @Test
    fun `crear un certificado y los datos de operador y guardarlos en la red`() {
        editor()
        abrirSeccion()
        assertTrue(hay("Solo si esta red te lo pide."))
        compose.onNodeWithTag("cert-ninguno").assertIsSelected()
        // Sin certificado no hay con qué iniciar sesión, ni sin nombre de operador nada que pedir al conectar.
        assertFalse(hay("Iniciar sesión en mi cuenta con el certificado"))
        assertFalse(hay("Pedir el estado de operador al conectar"))

        pulsar("cert-crear")
        espera("el certificado creado") { hayTag("cert-huella") }
        val creado = almacen.certs.value.single()
        assertEquals("RogerNet", creado.name)
        assertEquals("ECDSA P-256", creado.keyType)
        assertEquals(creado.fp, huellaEnPantalla())
        assertTrue(hay("Certificado creado. Copia la huella y dásela a quien administra la red"))
        assertTrue(hay("ECDSA P-256 · guardado el ") && hay(" · vale hasta el "))
        compose.onNodeWithTag("cert-" + creado.fp.take(8)).assertIsSelected()

        // Copiar la huella: queda en el portapapeles tal cual, y lo confirma el propio botón un momento.
        val portapapeles = contexto.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        pulsar("cert-copiar")
        espera("la confirmación de la copia") { hay("Copiada") }
        assertEquals(creado.fp, portapapeles.primaryClip!!.getItemAt(0).text.toString())
        espera("el botón, otra vez como estaba") { !hay("Copiada") && hay("Copiar huella SPKI") }
        pulsar("cert-spki")
        espera("la otra huella copiada") { portapapeles.primaryClip?.getItemAt(0)?.text?.toString() == creado.spki }

        compose.onNodeWithText("Iniciar sesión en mi cuenta con el certificado").performScrollTo().assertIsOff().performClick()
        compose.onNodeWithTag("oper-nombre").performScrollTo().performTextInput("rogelio op")
        compose.onNodeWithTag("oper-clave").performScrollTo().performTextInput("secreto")
        compose.onNodeWithText("Pedir el estado de operador al conectar").performScrollTo().assertIsOn()
        captura("red-certificado")

        guardar()
        val g = guardada!!
        assertEquals(creado.fp, g.cert)
        assertTrue(g.saslExternal)
        // El nombre de operador no lleva espacios: no se dejan escribir.
        assertEquals("rogelioop", g.operName)
        assertEquals("secreto", g.operPassword)
        assertTrue(g.operAuto)
        assertEquals(red.copy(cert = g.cert, saslExternal = true, operName = "rogelioop", operPassword = "secreto"), g)
    }

    @Test
    fun `una red con certificado se abre desplegada y se puede dejar sin el`() {
        val c = almacen.create("RogerNet")
        editor(red.copy(cert = c.fp, saslExternal = true, operName = "rogelio", operAuto = false))
        espera("la sección, ya abierta") { hayTag("cert-huella") }
        assertEquals(c.fp, huellaEnPantalla())
        compose.onNodeWithText("Iniciar sesión en mi cuenta con el certificado").performScrollTo().assertIsOn()
        compose.onNodeWithText("Pedir el estado de operador al conectar").performScrollTo().assertIsOff()

        pulsar("cert-ninguno")
        espera("sin la tarjeta del certificado") { !hayTag("cert-huella") }
        guardar()
        assertEquals("", guardada!!.cert)
        // Sin certificado no se puede iniciar sesión con él.
        assertFalse(guardada!!.saslExternal)
        assertEquals("rogelio", guardada!!.operName)
        // El certificado sigue guardado en Onda, para esta u otra red.
        assertEquals(listOf(c.fp), almacen.certs.value.map { it.fp })
    }

    @Test
    fun `importar un certificado protegido pide la contrasena hasta que es la buena`() {
        val par = Certs.generateIdentity("de mi ordenador")
        val huella = Certs.details(par.cert).fingerprint
        archivos.elegidos = listOf(archivo("onda-escritorio.pem", Certs.exportIdentity(par, "clave larga ñ").toByteArray()))
        editor()
        abrirSeccion()

        pulsar("cert-importar")
        espera("la petición de la contraseña") { hay("La clave de este certificado está protegida con contraseña.") }
        assertEquals(listOf("*/*"), (archivos.pedido.single() as Array<*>).toList())
        compose.onNodeWithTag("cert-clave-si").assertIsNotEnabled()
        compose.onNodeWithTag("cert-clave").performTextInput("no es esta")
        // Es un campo de contraseña: lo escrito sale con puntos (se ve en la captura) y no se lee en voz alta.
        assertTrue(SemanticsProperties.Password in compose.onNodeWithTag("cert-clave").fetchSemanticsNode().config)
        captura("red-certificado-importar")
        compose.onNodeWithTag("cert-clave-si").performClick()
        espera("el aviso de contraseña equivocada") { hay("Esa contraseña no abre la clave. Prueba otra vez.") }
        // Vuelve a pedirla con el campo vacío.
        assertEquals("", compose.onNodeWithTag("cert-clave").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        assertTrue(almacen.certs.value.isEmpty())

        // Vale con la tecla «Hecho» del teclado, sin ir a por el botón.
        compose.onNodeWithTag("cert-clave").performTextInput("clave larga ñ")
        compose.onNodeWithTag("cert-clave").performImeAction()
        espera("el certificado importado") { hayTag("cert-huella") && !hayTag("cert-clave") }
        assertEquals(huella, huellaEnPantalla())
        assertTrue(hay("Certificado importado. Guarda los cambios para usarlo en esta red."))
        // Se llama como el archivo, y su clave ha quedado guardada: sirve para conectar.
        assertEquals("onda-escritorio", almacen.certs.value.single().name)
        assertEquals(huella, Certs.details(almacen.identity(huella)!!.cert).fingerprint)
        guardar()
        assertEquals(huella, guardada!!.cert)
    }

    @Test
    fun `importar el certificado y su clave en dos archivos`() {
        val par = Certs.generateIdentity("en dos partes")
        archivos.elegidos = listOf(archivo("cliente.crt", par.cert.toByteArray()), archivo("cliente.key", par.key.toByteArray()))
        editor()
        abrirSeccion()
        pulsar("cert-importar")
        espera("el certificado importado") { hayTag("cert-huella") }
        assertEquals(Certs.details(par.cert).fingerprint, huellaEnPantalla())
        assertEquals("cliente", almacen.certs.value.single().name)
    }

    @Test
    fun `lo que no se puede importar se explica`() {
        val par = Certs.generateIdentity("a medias")
        editor()
        abrirSeccion()

        // Un almacén .p12 (binario): se dice cómo convertirlo.
        archivos.elegidos = listOf(archivo("cliente.p12", byteArrayOf(0x30, 0x82.toByte(), 0x0a, 0x01, 0x02, 0x03)))
        pulsar("cert-importar")
        espera("la explicación del formato") { hay("No se ha podido importar") && hay("«cliente.p12» no está en formato PEM.") }
        assertTrue(hay("openssl pkcs12 -in cliente.p12 -out certificado.pem -nodes"))
        compose.onNodeWithText("Entendido").performClick()
        espera("el aviso cerrado") { !hay("No se ha podido importar") }

        // Solo el certificado, sin su clave.
        archivos.elegidos = listOf(archivo("solo.crt", par.cert.toByteArray()))
        pulsar("cert-importar")
        espera("la explicación de lo que falta") { hay("Ahí está el certificado, pero falta su clave privada.") }
        compose.onNodeWithText("Entendido").performClick()

        // Un archivo que no se deja leer.
        archivos.elegidos = listOf(Uri.parse("content://pruebas/no-existe.pem"))
        pulsar("cert-importar")
        espera("la explicación de que no se lee") { hay("No se puede leer «no-existe.pem».") }
        compose.onNodeWithText("Entendido").performClick()

        // Cancelar el selector no es un error.
        archivos.elegidos = emptyList()
        pulsar("cert-importar")
        compose.waitForIdle()
        assertFalse(hay("No se ha podido importar"))
        assertTrue(almacen.certs.value.isEmpty())
        compose.onNodeWithTag("cert-ninguno").assertIsSelected()
    }

    @Test
    fun `exportar con contrasena deja un archivo que se puede volver a importar`() {
        val c = almacen.create("Mi red de casa")
        val salida = ByteArrayOutputStream()
        archivos.destino = Uri.parse("content://pruebas/salida.pem")
        shadowOf(contexto.contentResolver).registerOutputStream(archivos.destino, salida)
        editor(red.copy(cert = c.fp))
        espera("la tarjeta del certificado") { hayTag("cert-exportar") }

        pulsar("cert-exportar")
        espera("el aviso de lo que lleva el archivo") { hay("El archivo lleva tu clave privada.") }
        captura("red-certificado-exportar")
        compose.onNodeWithTag("cert-exportar-clave").performTextInput("para el viaje")
        compose.onNodeWithTag("cert-exportar-repite").performTextInput("para el viage")
        compose.onNodeWithTag("cert-exportar-si").performClick()
        espera("el aviso de que no coinciden") { hay("Las contraseñas no coinciden.") }
        assertTrue(archivos.pedido.isEmpty())

        // En cuanto se corrige, el aviso se va.
        compose.onNodeWithTag("cert-exportar-repite").performTextReplacement("para el viaje")
        espera("el aviso quitado") { !hay("Las contraseñas no coinciden.") }
        compose.onNodeWithTag("cert-exportar-si").performClick()
        espera("guardado") { hay("Guardado en el archivo que has elegido.") }
        assertEquals("onda-Mi-red-de-casa.pem", archivos.pedido.single())

        val texto = salida.toString("UTF-8")
        assertTrue(texto.contains("-----BEGIN CERTIFICATE-----") && texto.contains("-----BEGIN ENCRYPTED PRIVATE KEY-----"))
        assertFalse(texto.contains("-----BEGIN PRIVATE KEY-----"))
        assertEquals(c.fp, Certs.details(Certs.importIdentity(listOf(texto), "para el viaje").cert).fingerprint)
    }

    @Test
    fun `exportar sin contrasena lo avisa y si no se elige donde no pasa nada`() {
        val c = almacen.create("RogerNet")
        editor(red.copy(cert = c.fp))
        espera("la tarjeta del certificado") { hayTag("cert-exportar") }

        // Se cierra el selector sin elegir: ni archivo ni aviso.
        archivos.destino = null
        pulsar("cert-exportar")
        espera("el diálogo") { hayTag("cert-exportar-si") }
        compose.onNodeWithTag("cert-exportar-si").performClick()
        espera("el diálogo cerrado") { !hayTag("cert-exportar-si") && archivos.pedido.size == 1 }
        compose.waitForIdle()
        assertFalse(hay("Guardado en el archivo"))
        assertFalse(hay("No se ha podido exportar"))

        val salida = ByteArrayOutputStream()
        archivos.destino = Uri.parse("content://pruebas/claro.pem")
        shadowOf(contexto.contentResolver).registerOutputStream(archivos.destino, salida)
        pulsar("cert-exportar")
        espera("el diálogo") { hayTag("cert-exportar-si") }
        compose.onNodeWithTag("cert-exportar-si").performClick()
        espera("guardado, con su aviso") { hay("sin contraseña: tenlo en un sitio seguro.") }
        assertEquals(c.fp, Certs.details(Certs.importIdentity(listOf(salida.toString("UTF-8"))).cert).fingerprint)
    }

    @Test
    fun `si el archivo no se puede escribir se dice y no se da por guardado`() {
        val c = almacen.create("RogerNet")
        // Un sitio en el que no se puede escribir.
        archivos.destino = Uri.parse("content://pruebas/sin-sitio.pem")
        shadowOf(contexto.contentResolver).registerOutputStream(archivos.destino, object : OutputStream() {
            override fun write(b: Int) = throw IOException("No queda sitio")
        })
        editor(red.copy(cert = c.fp))
        espera("la tarjeta del certificado") { hayTag("cert-exportar") }
        pulsar("cert-exportar")
        espera("el diálogo") { hayTag("cert-exportar-si") }
        compose.onNodeWithTag("cert-exportar-si").performClick()
        espera("el aviso del fallo") { hay("No se ha podido exportar") && hay("No se ha podido escribir el archivo.") }
        assertFalse(hay("Guardado en el archivo"))
    }

    @Test
    fun `eliminar un certificado avisa de las redes que lo usan y lo quita de esta`() {
        val c = almacen.create("RogerNet")
        val otro = almacen.create("Otra red")
        editor(red.copy(cert = c.fp), usadoPor = listOf("RogerNet", "Casa"))
        espera("la tarjeta del certificado") { hayTag("cert-eliminar") }

        pulsar("cert-eliminar")
        espera("la pregunta") { hay("Eliminar el certificado") && hay("Se borrará «RogerNet» con su clave y no se podrá recuperar") }
        assertTrue(hay("Lo usan las redes RogerNet, Casa, que se quedarán sin certificado."))
        compose.onNodeWithText("Cancelar").performClick()
        espera("la pregunta cerrada") { !hay("Se borrará «RogerNet»") }
        assertTrue(borrados.isEmpty())

        pulsar("cert-eliminar")
        espera("la pregunta") { hayTag("cert-eliminar-si") }
        compose.onNodeWithTag("cert-eliminar-si").performClick()
        espera("sin el certificado") { !hayTag("cert-huella") && !hayTag("cert-" + c.fp.take(8)) }
        assertEquals(listOf(c.fp), borrados)
        compose.onNodeWithTag("cert-ninguno").assertIsSelected()
        // El otro sigue ahí, sin elegir.
        assertTrue(hayTag("cert-" + otro.fp.take(8)))
        guardar()
        assertEquals("", guardada!!.cert)
    }

    @Test
    fun `sin conexion cifrada el certificado no se presenta y se avisa`() {
        val c = almacen.create("RogerNet")
        editor(red.copy(cert = c.fp, tls = false, port = 6667))
        espera("el aviso") { hay("Solo se presenta en conexiones cifradas: activa «Conexión cifrada».") }
        compose.onNodeWithText("Conexión cifrada").performScrollTo().performClick()
        espera("sin el aviso, con los datos del certificado") { !hay("Solo se presenta en conexiones cifradas") && hay("ECDSA P-256 · guardado el ") }
    }

    @Test
    fun `un certificado que ya no esta guardado se dice y no se cambia nada sin querer`() {
        val perdida = "ab".repeat(32)
        editor(red.copy(cert = perdida, operName = "rogelio"))
        espera("el aviso") { hay("El certificado que tenía esta red ya no está guardado en este teléfono.") }
        assertFalse(hayTag("cert-huella"))
        guardar()
        assertEquals(perdida, guardada!!.cert)

        pulsar("cert-ninguno")
        espera("sin el aviso") { !hay("ya no está guardado") }
        guardar()
        assertEquals("", guardada!!.cert)
    }

    @Test
    fun `un certificado cuya clave ya no se puede abrir no se puede usar ni exportar`() {
        // Guardado con un almacén de claves que después deja de abrir lo suyo.
        val disco = MemoryStorage()
        val c = CertStore(disco, CajaRota()).create("RogerNet")
        almacen = CertStore(disco, CajaRota())
        editor(red.copy(cert = c.fp))
        espera("el aviso") { hay("Su clave ya no se puede abrir en este teléfono: no se puede usar.") }
        assertTrue(hay("RogerNet · ${c.fp.take(8)}… (no disponible)"))
        compose.onNodeWithTag("cert-exportar").performScrollTo().assertIsNotEnabled()
        assertNull(almacen.identity(c.fp))
    }

    @Test
    fun `la ficha de la red ofrece pedir y dejar el estado de operador`() {
        val hecho = ArrayList<String>()
        var estado by mutableStateOf(NetworkStatus("rogernet", "RogerNet", ConnState.CONNECTED, nick = "rogelio", wanted = true))
        val acciones = object : HomeActions {
            override fun requestOper(network: String) {
                hecho.add("pedir $network")
            }

            override fun dropOper(network: String) {
                hecho.add("dejar $network")
            }

            override fun enrollCert(network: String) {
                hecho.add("alta $network")
            }
        }
        compose.setContent {
            OndaTheme(ThemeMode.LIGHT) {
                NetworkSheet("rogernet", Muestras.inicio.copy(networks = listOf(estado)), acciones, onDismiss = { hecho.add("cerrar") })
            }
        }

        // 1. Una red sin nada de esto: la ficha de siempre.
        espera("la ficha") { hay("Conectado como rogelio") && hay("Desconectar") }
        assertFalse(hay("operador") || hay("certificado"))

        // 2. Con nombre de operador guardado en la red: se puede pedir el estado.
        estado = estado.copy(canOper = true)
        espera("la opción de pedirlo") { hay("Pedir el estado de operador") }
        assertFalse(hay("Dejar el estado de operador"))
        compose.onNodeWithText("Pedir el estado de operador").performClick()
        assertEquals(listOf("cerrar", "pedir rogernet"), hecho)

        // 3. Ya operador: se lee arriba, y lo que se ofrece es dejarlo.
        hecho.clear()
        estado = estado.copy(oper = true)
        espera("el estado de operador a la vista") { hay("Conectado como rogelio · operador de red") && hay("Dejar el estado de operador") }
        assertFalse(hay("Pedir el estado de operador"))
        captura("red-operador")
        compose.onNodeWithText("Dejar el estado de operador").performClick()
        assertEquals(listOf("cerrar", "dejar rogernet"), hecho)

        // 4. La red aún no conoce el certificado (se ha entrado con la contraseña): se ofrece darlo de alta.
        hecho.clear()
        estado = estado.copy(oper = false, canOper = false, certUnknown = true)
        espera("la opción de darlo de alta") { hay("Dar de alta mi certificado") && hay("Para entrar en tu cuenta con él, sin contraseña.") }
        compose.onNodeWithText("Dar de alta mi certificado").performClick()
        assertEquals(listOf("cerrar", "alta rogernet"), hecho)

        // 5. Sin conexión no se ofrece nada de esto.
        estado = estado.copy(state = ConnState.DISCONNECTED, canOper = true, certUnknown = true)
        espera("sin esas opciones") { hay("Conectar") && !hay("Pedir el estado de operador") && !hay("Dar de alta mi certificado") }
    }
}
