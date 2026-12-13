package es.rogertp.onda.service

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import es.rogertp.onda.MainActivity
import es.rogertp.onda.R
import es.rogertp.onda.core.engine.EngineEvent
import es.rogertp.onda.core.model.BufferId
import es.rogertp.onda.ui.components.initialOf
import es.rogertp.onda.ui.theme.avatarColor

/**
 * Avisos de menciones y privados: uno por chat con sus últimos mensajes, respuesta rápida y «marcar como leído».
 * Se usa siempre desde el hilo principal.
 */
class Notifier(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)
    private val recent = HashMap<BufferId, ArrayList<EngineEvent.Notify>>()
    private val faces = HashMap<String, IconCompat>()

    fun createChannels() {
        val system = context.getSystemService(NotificationManager::class.java) ?: return
        val messages = NotificationChannel(CHANNEL_MESSAGES, context.getString(R.string.avisos_mensajes), NotificationManager.IMPORTANCE_HIGH).apply {
            description = context.getString(R.string.avisos_mensajes_desc)
            enableLights(true)
            lightColor = ContextCompat.getColor(context, R.color.onda_azul)
        }
        val connection = NotificationChannel(CHANNEL_CONNECTION, context.getString(R.string.avisos_conexion), NotificationManager.IMPORTANCE_LOW).apply {
            description = context.getString(R.string.avisos_conexion_desc)
            setShowBadge(false)
        }
        system.createNotificationChannels(listOf(messages, connection))
    }

    /** Hay permiso para enseñar avisos (en Android 13+ lo concede el usuario). */
    fun allowed(): Boolean = manager.areNotificationsEnabled()

    fun handle(event: EngineEvent) {
        when (event) {
            is EngineEvent.Notify -> show(event)
            is EngineEvent.Read -> clear(event.buffer)
            is EngineEvent.Renamed -> clear(event.from)
            else -> Unit
        }
    }

    @SuppressLint("MissingPermission")
    private fun show(n: EngineEvent.Notify) {
        if (!allowed()) return
        val list = recent.getOrPut(n.buffer) { ArrayList() }
        list.add(n)
        while (list.size > MAX_MESSAGES) list.removeAt(0)

        val me = Person.Builder().setName(context.getString(R.string.tu)).build()
        val style = NotificationCompat.MessagingStyle(me)
        if (!n.isPrivate) style.setConversationTitle(n.title).setGroupConversation(true)
        for (m in list) style.addMessage(m.text, m.time, person(m.nick))

        val uri = chatUri(n.buffer)
        val fixed = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        // La respuesta escrita viaja dentro del propio aviso: Android exige que ese sea modificable.
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).setAction(ACTION_OPEN).setData(uri), fixed)
        val read = PendingIntent.getBroadcast(context, 0, Intent(context, NotificationReceiver::class.java).setAction(ACTION_READ).setData(uri), fixed)
        val changeable = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        val reply = PendingIntent.getBroadcast(context, 0, Intent(context, NotificationReceiver::class.java).setAction(ACTION_REPLY).setData(uri), changeable)

        val replyAction = NotificationCompat.Action.Builder(R.drawable.ic_aviso, context.getString(R.string.responder), reply)
            .addRemoteInput(RemoteInput.Builder(KEY_REPLY).setLabel(context.getString(R.string.escribe_respuesta)).build())
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .setAllowGeneratedReplies(true)
            .build()
        val readAction = NotificationCompat.Action.Builder(R.drawable.ic_aviso, context.getString(R.string.marcar_leido), read)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()

        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_aviso)
            .setColor(ContextCompat.getColor(context, R.color.onda_azul))
            .setStyle(style)
            .setSubText(n.networkName)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setWhen(n.time)
            .setShowWhen(true)
            .addAction(replyAction)
            .addAction(readAction)
            .build()
        runCatching { manager.notify(n.buffer.toString(), ID_MESSAGE, notification) }
    }

    private fun clear(buffer: BufferId) {
        recent.remove(buffer)
        runCatching { manager.cancel(buffer.toString(), ID_MESSAGE) }
    }

    private fun person(nick: String): Person = Person.Builder().setName(nick).setKey(nick).setIcon(face(nick)).build()

    /** El mismo círculo de color con la inicial que se ve dentro de la app. */
    private fun face(nick: String): IconCompat = faces.getOrPut(nick.lowercase()) {
        if (faces.size > 200) faces.clear()
        val size = (48 * context.resources.displayMetrics.density).toInt().coerceIn(48, 192)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = avatarColor(nick).toArgb()
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.color = 0xFFFFFFFF.toInt()
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        paint.textSize = size * 0.46f
        val y = size / 2f - (paint.descent() + paint.ascent()) / 2f
        canvas.drawText(initialOf(nick), size / 2f, y, paint)
        IconCompat.createWithBitmap(bitmap)
    }

    companion object {
        const val CHANNEL_MESSAGES = "mensajes"
        const val CHANNEL_CONNECTION = "conexion"
        const val ACTION_OPEN = "es.rogertp.onda.ABRIR_CHAT"
        const val ACTION_REPLY = "es.rogertp.onda.RESPONDER"
        const val ACTION_READ = "es.rogertp.onda.LEIDO"
        const val ACTION_DISCONNECT = "es.rogertp.onda.DESCONECTAR"
        const val KEY_REPLY = "respuesta"
        const val ID_MESSAGE = 1
        const val ID_CONNECTION = 2
        private const val MAX_MESSAGES = 6

        /** Cada chat tiene su dirección: así Android no mezcla los avisos de un chat con los de otro. */
        fun chatUri(id: BufferId): Uri = Uri.Builder().scheme("onda").authority("chat").appendPath(id.network).appendPath(id.key).build()

        fun chatOf(intent: Intent?): BufferId? {
            val parts = intent?.data?.takeIf { it.scheme == "onda" && it.authority == "chat" }?.pathSegments ?: return null
            return if (parts.size == 2 && parts[0].isNotEmpty() && parts[1].isNotEmpty()) BufferId(parts[0], parts[1]) else null
        }
    }
}
