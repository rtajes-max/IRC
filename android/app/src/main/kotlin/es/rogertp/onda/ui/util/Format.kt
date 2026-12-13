package es.rogertp.onda.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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

/**
 * Fechas y números se escriben en el idioma de los textos de la app, que puede no ser el del móvil
 * (así no sale «Monday, 3 de March»), con las costumbres del país del móvil.
 */
@Composable
fun appLocale(): Locale {
    val device = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val language = stringResource(R.string.idioma)
    return remember(device, language) {
        if (device.language == language) device
        else runCatching { Locale.Builder().setLanguage(language).setRegion(device.country).build() }.getOrElse { Locale.forLanguageTag(language) }
    }
}

/** «Hoy», «Ayer» o la fecha completa, para separar los días de una conversación. */
@Composable
fun dayLabel(time: Long, now: Long = System.currentTimeMillis()): String {
    val zone = ZoneId.systemDefault()
    val day = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val locale = appLocale()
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
    val locale = appLocale()
    return when (val days = ChronoUnit.DAYS.between(day, today)) {
        0L -> ChatLayout.clock(time)
        1L -> stringResource(R.string.ayer).lowercase(locale)
        else -> if (days in 2..6) day.format(DateTimeFormatter.ofPattern("EEE", locale)).trimEnd('.') else day.format(DateTimeFormatter.ofPattern("d/M/yy", locale))
    }
}
