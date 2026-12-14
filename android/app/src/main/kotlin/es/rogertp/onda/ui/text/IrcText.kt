package es.rogertp.onda.ui.text

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import es.rogertp.onda.core.irc.Formatting
import es.rogertp.onda.core.irc.Segment

/** Convierte el texto de un mensaje IRC (colores y estilos de mIRC, enlaces, canales) en texto con formato. */
object IrcText {
    private val URL = Regex("""(?:https?://|www\.)[^\s<>"\u0000-\u001f]+""", RegexOption.IGNORE_CASE)

    /** Un canal: almohadilla al principio de palabra y al menos una letra, para no enlazar «#1» ni «C#». */
    private val CHANNEL = Regex("""(?<![\w#&/.])#(?=[^\s,]*\p{L})[^\s,:;!?()<>"']{1,49}""")

    private const val TRAILING = ".,;:!?)]}'\"…"

    // La paleta de mIRC está pensada para fondo blanco o negro puros; sobre las burbujas se ajusta a cada tema.
    private val LIGHT = longArrayOf(
        0xFF5F6368, 0xFF000000, 0xFF00007F, 0xFF007A00, 0xFFD50000, 0xFF7F0000, 0xFF9C009C, 0xFFB85C00,
        0xFF7A6800, 0xFF008A00, 0xFF007A7A, 0xFF00789A, 0xFF0000FC, 0xFFC000C0, 0xFF5F5F5F, 0xFF8A8A8A,
    )
    private val DARK = longArrayOf(
        0xFFFFFFFF, 0xFF9AA0A6, 0xFF8C9EFF, 0xFF66BB6A, 0xFFFF6B6B, 0xFFE57373, 0xFFCE93D8, 0xFFFFB74D,
        0xFFFFEB3B, 0xFF69F0AE, 0xFF4DD0E1, 0xFF80DEEA, 0xFF82B1FF, 0xFFFF80FF, 0xFF9E9E9E, 0xFFD2D2D2,
    )

    private fun classic(i: Int): Color = Color(0xFF000000L or Formatting.MIRC_COLORS[i].toLong())

    private fun style(seg: Segment, dark: Boolean): SpanStyle? {
        if (seg.plain) return null
        var fg: Color = Color.Unspecified
        var bg: Color = Color.Unspecified
        if (seg.fg != -1 && seg.bg != -1) {
            fg = classic(seg.fg)
            bg = classic(seg.bg)
        } else if (seg.fg != -1) {
            fg = Color(if (dark) DARK[seg.fg] else LIGHT[seg.fg])
        } else if (seg.bg != -1) {
            bg = classic(seg.bg).copy(alpha = 0.35f)
        }
        if (seg.reverse) {
            fg = if (dark) Color(0xFF111318) else Color.White
            bg = if (dark) Color(0xFFE2E2E9) else Color(0xFF2E3036)
        }
        val deco = when {
            seg.underline && seg.strike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
            seg.underline -> TextDecoration.Underline
            seg.strike -> TextDecoration.LineThrough
            else -> null
        }
        return SpanStyle(
            color = fg,
            background = bg,
            fontWeight = if (seg.bold) FontWeight.Bold else null,
            fontStyle = if (seg.italic) FontStyle.Italic else null,
            fontFamily = if (seg.mono) FontFamily.Monospace else null,
            textDecoration = deco,
        )
    }

    /** Dónde hay enlaces web en un texto sin códigos: (inicio, fin, dirección). */
    fun findUrls(plain: String): List<Triple<Int, Int, String>> {
        if (!plain.contains("://") && !plain.contains("www.", ignoreCase = true)) return emptyList()
        return URL.findAll(plain).map { m ->
            var end = m.range.last + 1
            while (end > m.range.first + 4 && plain[end - 1] in TRAILING) {
                // Un paréntesis de cierre forma parte de la dirección si dentro hay uno de apertura (Wikipedia).
                if (plain[end - 1] == ')' && plain.substring(m.range.first, end - 1).count { it == '(' } >
                    plain.substring(m.range.first, end - 1).count { it == ')' }
                ) break
                end--
            }
            val text = plain.substring(m.range.first, end)
            Triple(m.range.first, end, if (text.startsWith("www.", ignoreCase = true)) "https://$text" else text)
        }.toList()
    }

    fun findChannels(plain: String): List<Pair<Int, Int>> {
        if (!plain.contains('#')) return emptyList()
        return CHANNEL.findAll(plain).map { m ->
            var end = m.range.last + 1
            while (end > m.range.first + 2 && plain[end - 1] in ".-…") end--
            m.range.first to end
        }.toList()
    }

    fun build(
        text: String,
        dark: Boolean,
        linkColor: Color,
        onChannel: ((String) -> Unit)? = null,
        prefix: AnnotatedString? = null,
    ): AnnotatedString {
        val segments = Formatting.parse(text)
        val b = AnnotatedString.Builder(text.length + 16)
        if (prefix != null) b.append(prefix)
        val base = b.length
        for (seg in segments) {
            val st = style(seg, dark)
            if (st == null) {
                b.append(seg.text)
            } else {
                val from = b.length
                b.append(seg.text)
                b.addStyle(st, from, b.length)
            }
        }
        val plain = if (segments.size == 1) segments[0].text else segments.joinToString("") { it.text }
        val links = TextLinkStyles(style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
        val urls = findUrls(plain)
        for ((from, to, url) in urls) b.addLink(LinkAnnotation.Url(url, links), base + from, base + to)
        if (onChannel != null) {
            val chanStyle = TextLinkStyles(style = SpanStyle(color = linkColor, fontWeight = FontWeight.Medium))
            for ((from, to) in findChannels(plain)) {
                if (urls.any { from < it.second && to > it.first }) continue
                val name = plain.substring(from, to)
                b.addLink(LinkAnnotation.Clickable("canal:$name", chanStyle) { onChannel(name) }, base + from, base + to)
            }
        }
        return b.toAnnotatedString()
    }
}
