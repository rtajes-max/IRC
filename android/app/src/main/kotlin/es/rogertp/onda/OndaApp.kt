package es.rogertp.onda

import android.app.Application
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import es.rogertp.onda.core.cert.SecretBox
import es.rogertp.onda.core.engine.ChatEngine
import es.rogertp.onda.core.engine.FileStorage
import es.rogertp.onda.core.net.SocketTransports
import es.rogertp.onda.core.net.TransportFactory
import es.rogertp.onda.service.ConnectionService
import es.rogertp.onda.service.Connectivity
import es.rogertp.onda.service.KeystoreBox
import es.rogertp.onda.service.Notifier
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.io.File

/**
 * La app entera comparte un único motor de chat, que vive mientras viva el proceso (haya o no pantalla abierta).
 */
open class OndaApp : Application() {
    lateinit var engine: ChatEngine
        private set
    lateinit var notifier: Notifier
        private set

    private val scope = MainScope()
    private var serviceWanted = false
    private var serviceRunning = false

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        notifier = Notifier(this).also { it.createChannels() }
        engine = ChatEngine(FileStorage(File(filesDir, "onda")), transports(), secrets = secrets())
        engine.clientVersion = "Onda IRC ${BuildConfig.VERSION_NAME} (Android)"
        engine.onError = { Log.e("Onda", "Fallo interno del motor", it) }

        // Los avisos no dependen de que haya una pantalla abierta: se escuchan desde aquí.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { engine.events.collect { notifier.handle(it) } }
        Connectivity(this, engine).start()
        engine.start()

        scope.launch {
            combine(engine.config, engine.networks) { config, networks ->
                config.onboarded && config.settings.keepConnected && networks.any { it.wanted }
            }.distinctUntilChanged().debounce(800).collect { wanted ->
                serviceWanted = wanted
                syncService()
            }
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                engine.resume()
                // Android puede haber parado el servicio por su cuenta: con la app delante se vuelve a pedir.
                if (serviceWanted && !ConnectionService.active) serviceRunning = false
                syncService()
            }

            override fun onStop(owner: LifecycleOwner) {
                engine.persistNow()
            }
        })
    }

    /** Cómo se abren las conexiones (las pruebas lo cambian para hablar con un servidor de mentira). */
    protected open fun transports(): TransportFactory = SocketTransports

    /** Con qué se cifran en disco las contraseñas y las claves de los certificados: el almacén de claves de Android. */
    protected open fun secrets(): SecretBox? = KeystoreBox()

    private fun syncService() {
        if (serviceWanted == serviceRunning) return
        if (ConnectionService.sync(this, serviceWanted)) serviceRunning = serviceWanted
    }
}
