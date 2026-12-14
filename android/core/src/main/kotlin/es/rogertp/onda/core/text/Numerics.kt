package es.rogertp.onda.core.text

import es.rogertp.onda.core.irc.IrcMessage
import java.util.Calendar
import java.util.TimeZone

/**
 * Presentación de las respuestas numéricas del servidor: a qué ventana van y con qué texto.
 *
 * - Las respuestas a una consulta del usuario (WHOIS, WHOWAS, ausencia) van al chat abierto.
 * - Los datos de un canal (quién puso el tema, cuándo se creó, sus modos) van a ese canal.
 * - El resto, a la consola de la red.
 */
data class NumericView(val where: Where, val text: String, val channel: String = "", val error: Boolean = false, val info: Boolean = false) {
    enum class Where { ACTIVE, CHANNEL, STATUS }
}

object Numerics {
    /** Respuestas de WHOIS y WHOWAS. */
    val WHOIS = setOf(
        "301", "307", "310", "311", "312", "313", "314", "317", "318", "319", "320", "330", "335", "338", "369",
        "378", "379", "671", "276",
    )

    private fun p2(v: Int): String = if (v < 10) "0$v" else v.toString()

    /** Fecha y hora locales «dd/MM/yyyy HH:mm» a partir de segundos desde 1970. */
    fun whenText(epoch: String, zone: TimeZone = TimeZone.getDefault()): String {
        val n = epoch.toLongOrNull() ?: return epoch
        if (n <= 0) return epoch
        val c = Calendar.getInstance(zone)
        c.timeInMillis = n * 1000
        return "${p2(c.get(Calendar.DAY_OF_MONTH))}/${p2(c.get(Calendar.MONTH) + 1)}/${c.get(Calendar.YEAR)} " +
            "${p2(c.get(Calendar.HOUR_OF_DAY))}:${p2(c.get(Calendar.MINUTE))}"
    }

    /** Duración legible: «3 d 2 h», «5 h 12 min», «40 s». */
    fun duration(secondsIn: Long): String {
        var s = maxOf(0, secondsIn)
        val d = s / 86400
        s %= 86400
        val h = s / 3600
        s %= 3600
        val m = s / 60
        s %= 60
        return when {
            d > 0 -> "$d d" + if (h > 0) " $h h" else ""
            h > 0 -> "$h h" + if (m > 0) " $m min" else ""
            m > 0 -> "$m min" + if (s > 0) " $s s" else ""
            else -> "$s s"
        }
    }

    /** Errores frecuentes del servidor, en español llano. Devuelve el texto y, si procede, el canal al que va. */
    fun error(command: String, p: List<String>): Pair<String, String?>? {
        val a = p.getOrElse(1) { "" }
        val b = p.getOrElse(2) { "" }
        if (a.isEmpty()) return null
        return when (command) {
            "401" -> "$a no está conectado ahora mismo (no hay nadie con ese nick)." to null
            "403" -> "No existe el canal $a." to null
            "404" -> "No puedes escribir en $a: el canal es moderado o te han vetado." to a
            "405" -> "No puedes entrar en $a: estás en demasiados canales." to null
            "432" -> "El apodo «$a» no es válido en esta red." to null
            "433" -> "El apodo «$a» ya lo está usando otra persona." to null
            "441" -> "$a no está en $b." to b
            "442" -> "No estás en $a." to a
            "443" -> "$a ya está en $b." to b
            "471" -> "No puedes entrar en $a: está lleno." to null
            "473" -> "No puedes entrar en $a: solo se entra con invitación." to null
            "474" -> "No puedes entrar en $a: estás vetado." to null
            "475" -> "No puedes entrar en $a: hace falta la clave." to null
            "477" -> "No puedes entrar en $a: hace falta tener el apodo registrado." to null
            "482" -> "No eres operador de $a: el servidor ha rechazado el cambio (necesitas @)." to a
            else -> null
        }
    }

    fun describe(msg: IrcMessage, zone: TimeZone = TimeZone.getDefault()): NumericView? {
        val p = msg.params
        val nick = msg.param(1)
        val last = msg.last
        if (msg.command in WHOIS) {
            val text = when (msg.command) {
                "311" -> "$nick es ${msg.param(2)}@${msg.param(3)}" + if (msg.param(5).isNotEmpty()) " (${msg.param(5)})" else ""
                "314" -> "$nick era ${msg.param(2)}@${msg.param(3)}" + if (msg.param(5).isNotEmpty()) " (${msg.param(5)})" else ""
                "312" -> "$nick está en el servidor ${msg.param(2)}" + if (msg.param(3).isNotEmpty()) " (${msg.param(3)})" else ""
                "313" -> "$nick es operador de la red"
                "317" -> {
                    val idle = msg.param(2).toLongOrNull() ?: 0
                    val signon = if (p.size > 4) msg.param(3) else ""
                    "$nick lleva ${duration(idle)} inactivo" + if (signon.isNotEmpty()) "; conectado desde el ${whenText(signon, zone)}" else ""
                }
                "318" -> "Fin de la información de $nick"
                "369" -> "Fin del historial de $nick"
                "319" -> "$nick está en: ${last.trim()}"
                "330" -> "$nick ha iniciado sesión como ${msg.param(2)}"
                "301" -> "$nick está ausente: $last"
                "338" -> "$nick se conecta desde " + (if (p.size > 3) p.subList(2, p.size - 1).joinToString(" ") else "").ifEmpty { last }
                else -> "$nick ${if (p.size > 3) p.drop(2).joinToString(" ") else last}".trim()
            }
            return NumericView(NumericView.Where.ACTIVE, text)
        }
        error(msg.command, p)?.let { (text, channel) ->
            return if (channel != null) NumericView(NumericView.Where.CHANNEL, text, channel, error = true)
            else NumericView(NumericView.Where.ACTIVE, text, error = true)
        }
        return when (msg.command) {
            "333" -> NumericView(NumericView.Where.CHANNEL, "Tema puesto por ${msg.param(2).substringBefore('!')} el ${whenText(msg.param(3), zone)}", nick, info = true)
            "329" -> NumericView(NumericView.Where.CHANNEL, "Canal creado el ${whenText(msg.param(2), zone)}", nick, info = true)
            "324" -> NumericView(NumericView.Where.CHANNEL, "Modos del canal: ${p.drop(2).joinToString(" ")}", nick, info = true)
            else -> null
        }
    }
}
