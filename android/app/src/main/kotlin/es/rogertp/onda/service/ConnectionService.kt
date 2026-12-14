package es.rogertp.onda.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import es.rogertp.onda.MainActivity
import es.rogertp.onda.OndaApp
import es.rogertp.onda.R
import es.rogertp.onda.core.model.ConnState
import es.rogertp.onda.core.model.NetworkStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Mantiene viva la app (y con ella la conexión al chat) cuando no está a la vista. No hace nada más:
 * las conexiones son del motor; este servicio solo le dice a Android que hay algo en marcha y lo enseña
 * en un aviso fijo.
 */
@SuppressLint("MissingPermission")
class ConnectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val engine = (application as OndaApp).engine
        try {
            // Hay que responder a cada petición de arranque, aunque el servicio ya estuviera en marcha.
            ServiceCompat.startForeground(this, Notifier.ID_CONNECTION, build(title(engine.networks.value)), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (e: Exception) {
            // Android no deja arrancarlo ahora (app en segundo plano): se volverá a pedir al abrir la app.
            stopSelf()
            return START_NOT_STICKY
        }
        active = true
        // Sin permiso para avisar Android descarta el aviso fijo: se repone en cuanto lo haya (ver [refresh]).
        shown = NotificationManagerCompat.from(this).areNotificationsEnabled()
        if (!running) {
            running = true
            scope.launch {
                engine.networks.map { title(it) }.distinctUntilChanged().collect { text ->
                    val manager = NotificationManagerCompat.from(this@ConnectionService)
                    if (manager.areNotificationsEnabled()) {
                        runCatching { manager.notify(Notifier.ID_CONNECTION, build(text)) }
                        shown = true
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        active = false
        scope.cancel()
        super.onDestroy()
    }

    private fun title(networks: List<NetworkStatus>): String {
        val wanted = networks.filter { it.wanted }
        val connected = wanted.filter { it.state == ConnState.CONNECTED }
        return when {
            connected.size == 1 -> getString(R.string.servicio_conectado_a, connected[0].name)
            connected.size > 1 -> resources.getQuantityString(R.plurals.servicio_conectado_redes, connected.size, connected.size)
            wanted.any { it.state == ConnState.CONNECTING } -> getString(R.string.servicio_conectando)
            else -> getString(R.string.servicio_sin_conexion)
        }
    }

    private fun build(title: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val quit = PendingIntent.getBroadcast(
            this,
            0,
            Intent(this, NotificationReceiver::class.java).setAction(Notifier.ACTION_DISCONNECT),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, Notifier.CHANNEL_CONNECTION)
            .setSmallIcon(R.drawable.ic_aviso)
            .setColor(ContextCompat.getColor(this, R.color.onda_azul))
            .setContentTitle(title)
            .setContentText(getString(R.string.servicio_abrir))
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.desconectar), quit)
            .build()
    }

    companion object {
        /** El servicio está en marcha. Lo dice él mismo, porque Android puede pararlo o reiniciarlo por su cuenta. */
        @Volatile
        var active = false
            private set

        /** El aviso fijo se ha llegado a enseñar. */
        private var shown = false

        /** La app vuelve a estar delante: si el aviso fijo se descartó por falta de permiso y ya lo hay, se repone. */
        fun refresh(context: Context) {
            if (active && !shown && NotificationManagerCompat.from(context).areNotificationsEnabled()) sync(context, true)
        }

        /** Arranca o para el servicio. Devuelve false si Android no ha dejado arrancarlo ahora. */
        fun sync(context: Context, wanted: Boolean): Boolean {
            val intent = Intent(context, ConnectionService::class.java)
            return try {
                if (wanted) ContextCompat.startForegroundService(context, intent) else context.stopService(intent)
                true
            } catch (e: Exception) {
                false
            }
        }
    }
}
