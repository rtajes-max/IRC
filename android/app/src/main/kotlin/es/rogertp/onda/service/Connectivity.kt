package es.rogertp.onda.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import es.rogertp.onda.core.engine.ChatEngine

/** Avisa al motor cuando el móvil gana, pierde o cambia de conexión (wifi ↔ datos) para que reconecte al momento. */
class Connectivity(context: Context, private val engine: ChatEngine) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)

    fun start() {
        val cm = manager ?: return
        try {
            if (cm.activeNetwork == null) engine.networkChanged(false)
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    engine.networkChanged(true)
                }

                override fun onLost(network: Network) {
                    engine.networkChanged(false)
                }
            })
        } catch (e: Exception) {
            // Sin este aviso el motor sigue reintentando por su cuenta, solo que algo más despacio.
        }
    }
}
