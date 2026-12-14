package es.rogertp.onda

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import es.rogertp.onda.core.model.ChannelListState
import es.rogertp.onda.core.model.ChatStyle
import es.rogertp.onda.core.model.Settings
import es.rogertp.onda.core.model.ThemeMode
import es.rogertp.onda.ui.chat.ChatScreen
import es.rogertp.onda.ui.chat.ChatSheet
import es.rogertp.onda.ui.chat.NoChatActions
import es.rogertp.onda.ui.home.HomeScreen
import es.rogertp.onda.ui.home.HomeTab
import es.rogertp.onda.ui.home.NetworkSheet
import es.rogertp.onda.ui.home.NoHomeActions
import es.rogertp.onda.ui.profile.ProfileField
import es.rogertp.onda.ui.profile.ProfileScreen
import es.rogertp.onda.ui.welcome.WelcomeScreen
import es.rogertp.onda.ui.theme.OndaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Capturas de las pantallas con datos de ejemplo, al tamaño de un móvil como el Galaxy S22 Ultra o el A25
 * (384 dp de ancho). Se guardan en app/build/capturas.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "es-rES-w384dp-h832dp-xhdpi")
class CapturasTest {
    @get:Rule
    val compose = createComposeRule()

    private fun captura(nombre: String, oscuro: Boolean = false, contenido: @Composable () -> Unit) {
        compose.setContent {
            OndaTheme(if (oscuro) ThemeMode.DARK else ThemeMode.LIGHT) { contenido() }
        }
        compose.waitForIdle()
        captureScreenRoboImage("build/capturas/$nombre.png")
    }

    @Test
    fun canal() = captura("canal") { ChatScreen(Muestras.canal, Settings(), NoChatActions, onBack = {}) }

    @Test
    fun canalOscuro() = captura("canal-oscuro", oscuro = true) { ChatScreen(Muestras.canal, Settings(), NoChatActions, onBack = {}) }

    @Test
    fun canalCompacto() = captura("canal-compacto") { ChatScreen(Muestras.canal, Settings(chatStyle = ChatStyle.COMPACT), NoChatActions, onBack = {}) }

    @Test
    fun privado() = captura("privado") { ChatScreen(Muestras.privado, Settings(), NoChatActions, onBack = {}) }

    @Test
    fun fichaPersona() = captura("ficha-persona") {
        ChatScreen(Muestras.canal, Settings(), NoChatActions, whois = Muestras.whoisAna, initialSheet = ChatSheet.User("ana"), onBack = {})
    }

    @Test
    fun personas() = captura("personas", oscuro = true) {
        ChatScreen(Muestras.canal, Settings(), NoChatActions, initialSheet = ChatSheet.Users, onBack = {})
    }

    @Test
    fun bienvenida() = captura("bienvenida") { WelcomeScreen(onStart = { _, _ -> }, initialNick = "rogelio") }

    @Test
    fun bienvenidaOscura() = captura("bienvenida-oscura", oscuro = true) { WelcomeScreen(onStart = { _, _ -> }) }

    /** Con una red elegida de la lista completa: queda arriba, marcada, junto a las de siempre. */
    @Test
    fun bienvenidaOtraRed() = captura("bienvenida-otra-red") { WelcomeScreen(onStart = { _, _ -> }, initialNick = "EpOs", initialHost = "irc.undernet.org") }

    @Test
    fun elegirRed() = captura("elegir-red") { WelcomeScreen(onStart = { _, _ -> }, initialNick = "rogelio", initialPicker = true) }

    @Test
    fun canales() = captura("canales") { HomeScreen(Muestras.inicio, NoHomeActions, HomeTab.CHANNELS, {}) }

    @Test
    fun canalesOscuro() = captura("canales-oscuro", oscuro = true) { HomeScreen(Muestras.inicio, NoHomeActions, HomeTab.CHANNELS, {}) }

    @Test
    fun canalesVacio() = captura("canales-vacio") { HomeScreen(Muestras.inicioConectando, NoHomeActions, HomeTab.CHANNELS, {}) }

    @Test
    fun privados() = captura("privados") { HomeScreen(Muestras.inicio, NoHomeActions, HomeTab.PRIVATES, {}) }

    @Test
    fun privadosOscuro() = captura("privados-oscuro", oscuro = true) { HomeScreen(Muestras.inicio, NoHomeActions, HomeTab.PRIVATES, {}) }

    @Test
    fun privadosVacio() = captura("privados-vacio") { HomeScreen(Muestras.inicioSinPrivados, NoHomeActions, HomeTab.PRIVATES, {}) }

    @Test
    fun perfil() = captura("perfil") { ProfileScreen(Muestras.inicio, NoHomeActions, onBack = {}) }

    @Test
    fun perfilOscuro() = captura("perfil-oscuro", oscuro = true) { ProfileScreen(Muestras.perfilOcupado, NoHomeActions, onBack = {}, initialReconnect = true) }

    @Test
    fun perfilIdent() = captura("perfil-ident") { ProfileScreen(Muestras.inicio, NoHomeActions, onBack = {}, initialEdit = ProfileField.IDENT) }

    @Test
    fun perfilAlternativo() = captura("perfil-alternativo") { ProfileScreen(Muestras.inicio, NoHomeActions, onBack = {}, initialEdit = ProfileField.ALT_NICK) }

    @Test
    fun explorar() = captura("explorar") { HomeScreen(Muestras.inicio, NoHomeActions, HomeTab.EXPLORE, {}) }

    @Test
    fun explorarEspera() = captura("explorar-espera") {
        // Una red que no da la lista a quien acaba de llegar (UnrealIRCd, tal como viene): se espera y se pide sola.
        val espera = ChannelListState(loading = true, retryAt = System.currentTimeMillis() + 41_500, need = 60)
        HomeScreen(Muestras.inicio.copy(lists = mapOf("rogernet" to espera)), NoHomeActions, HomeTab.EXPLORE, {})
    }

    @Test
    fun yo() = captura("yo") { HomeScreen(Muestras.inicio, NoHomeActions, HomeTab.ME, {}) }

    @Test
    fun yoDosRedes() = captura("yo-dos-redes") { HomeScreen(Muestras.inicioDosRedes, NoHomeActions, HomeTab.ME, {}) }

    @Test
    fun redApartada() = captura("red-apartada") {
        HomeScreen(Muestras.inicioDosRedes, NoHomeActions, HomeTab.ME, {})
        NetworkSheet("chatzona", Muestras.inicioDosRedes, NoHomeActions, onDismiss = {})
    }

    @Test
    fun canalesDesconectado() = captura("canales-desconectado") { HomeScreen(Muestras.inicioDesconectado, NoHomeActions, HomeTab.CHANNELS, {}) }
}
