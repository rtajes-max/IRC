package es.rogertp.onda.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import es.rogertp.onda.OndaApp

/** Lo que se pulsa en los avisos sin abrir la app: responder, marcar como leído y desconectar. */
class NotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val engine = (context.applicationContext as? OndaApp)?.engine ?: return
        when (intent.action) {
            Notifier.ACTION_REPLY -> {
                val id = Notifier.chatOf(intent) ?: return
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notifier.KEY_REPLY)?.toString()?.replace('\n', ' ')?.trim()
                // Desde un aviso solo se mandan mensajes: una barra inicial no debe ejecutar una orden.
                if (!text.isNullOrEmpty()) engine.send(id, if (text.startsWith("/")) "/$text" else text)
                engine.markRead(id)
            }
            Notifier.ACTION_READ -> Notifier.chatOf(intent)?.let { engine.markRead(it) }
            // Se queda desconectado, también al volver a abrir la app, hasta que se pulse «Conectar».
            Notifier.ACTION_DISCONNECT -> engine.disconnectAll()
        }
    }
}
