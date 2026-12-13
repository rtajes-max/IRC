package es.rogertp.onda.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import es.rogertp.onda.R
import es.rogertp.onda.core.chat.ChatLayout
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Nombre llano del rango que da un prefijo de canal (@, +…), o null si no tiene. */
fun rankName(prefix: String): String? = when (prefix.firstOrNull()) {
    '~' -> "fundador"
    '&' -> "admin"
    '@' -> "op"
    '%' -> "medio op"
    '+' -> "voz"
    else -> null
}

private fun localeOf(config: android.content.res.Configuration): Locale = config.locales[0] ?: Locale.getDefault()

/** «Hoy», «Ayer» o la fecha completa, para separar los días de una conversación. */
@Composable
fun dayLabel(time: Long, now: Long = System.currentTimeMillis()): String {
    val zone = ZoneId.systemDefault()
    val day = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val locale = localeOf(LocalConfiguration.current)
    return when (ChronoUnit.DAYS.between(day, today)) {
        0L -> stringResource(R.string.hoy)
        1L -> stringResource(R.string.ayer)
        else -> {
            val pattern = if (day.year == today.year) "EEEE, d 'de' MMMM" else "d 'de' MMMM 'de' yyyy"
            day.format(DateTimeFormatter.ofPattern(pattern, locale)).replaceFirstChar { it.titlecase(locale) }
        }
    }
}

/** Hora corta para la lista de chats: «12:41» hoy, «ayer», el día de la semana o la fecha. */
@Composable
fun listTime(time: Long, now: Long = System.currentTimeMillis()): String {
    if (time <= 0) return ""
    val zone = ZoneId.systemDefault()
    val day: LocalDate = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val locale = localeOf(LocalConfiguration.current)
    return when (val days = ChronoUnit.DAYS.between(day, today)) {
        0L -> ChatLayout.clock(time)
        1L -> stringResource(R.string.ayer).lowercase(locale)
        else -> if (days in 2..6) day.format(DateTimeFormatter.ofPattern("EEE", locale)).trimEnd('.') else day.format(DateTimeFormatter.ofPattern("d/M/yy", locale))
    }
}
