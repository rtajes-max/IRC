package es.rogertp.onda

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import es.rogertp.onda.core.model.BufferId
import es.rogertp.onda.service.ConnectionService
import es.rogertp.onda.service.Notifier
import es.rogertp.onda.ui.nav.OndaRoot
import kotlinx.coroutines.flow.MutableStateFlow

/** La única pantalla de Android de la app: todo lo demás es Compose. */
class MainActivity : ComponentActivity() {
    /** Chat que hay que abrir porque se ha tocado su aviso. */
    private val openRequest = MutableStateFlow<BufferId?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as OndaApp
        // El logotipo se queda hasta saber si hay que enseñar la bienvenida o los chats (son unos milisegundos).
        splash.setKeepOnScreenCondition { !app.engine.loaded.value }
        if (savedInstanceState == null) openRequest.value = chatFrom(intent)
        setContent {
            OndaRoot(
                engine = app.engine,
                version = BuildConfig.VERSION_NAME,
                openRequest = openRequest,
                onDark = ::styleBars,
            )
        }
    }

    override fun onResume() {
        super.onResume()
        // Se vuelve de la pregunta de permiso o de los ajustes de Android: el aviso fijo puede hacer falta ahora.
        ConnectionService.refresh(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        chatFrom(intent)?.let { openRequest.value = it }
    }

    private fun chatFrom(intent: Intent?): BufferId? = if (intent?.action == Notifier.ACTION_OPEN) Notifier.chatOf(intent) else null

    /** Los iconos de la barra de estado y de navegación siguen al tema elegido en la app, no al del sistema. */
    private fun styleBars(dark: Boolean) {
        val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }
}
