package es.rogertp.onda.core.engine

import es.rogertp.onda.core.irc.Formatting
import es.rogertp.onda.core.irc.Irc
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Utilidades de texto del motor. */
internal object Text {
    private val ISO: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    fun isNickChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '-' || c == '[' || c == ']' || c == '\\' || c == '`' || c == '^' || c == '{' || c == '|' || c == '}'

    /** ¿Aparece [nick] en el texto como palabra suelta? */
    fun mentions(text: String, nick: String): Boolean {
        if (nick.isEmpty()) return false
        val t = Irc.lower(Formatting.strip(text))
        val n = Irc.lower(nick)
        var i = t.indexOf(n)
        while (i >= 0) {
            val before = if (i == 0) ' ' else t[i - 1]
            val after = if (i + n.length >= t.length) ' ' else t[i + n.length]
            if (!isNickChar(before) && !isNickChar(after)) return true
            i = t.indexOf(n, i + 1)
        }
        return false
    }

    private fun utf8(cp: Int): Int = when {
        cp < 0x80 -> 1
        cp < 0x800 -> 2
        cp < 0x10000 -> 3
        else -> 4
    }

    fun bytes(s: String): Int {
        var n = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            n += utf8(cp)
            i += Character.charCount(cp)
        }
        return n
    }

    /** Parte un texto largo en trozos de como mucho [maxBytes] bytes, por los espacios cuando se puede. */
    fun split(text: String, maxBytes: Int): List<String> {
        val out = ArrayList<String>()
        var rest = text
        while (bytes(rest) > maxBytes) {
            var used = 0
            var i = 0
            var lastSpace = -1
            while (i < rest.length) {
                val cp = rest.codePointAt(i)
                val n = utf8(cp)
                if (used + n > maxBytes) break
                if (cp == ' '.code) lastSpace = i
                used += n
                i += Character.charCount(cp)
            }
            val cut = if (lastSpace > i / 2) lastSpace else i
            if (cut <= 0) break
            out += rest.substring(0, cut).trimEnd()
            rest = rest.substring(cut).trimStart()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    /** Hora del servidor (etiqueta `time`) en milisegundos, o null. */
    fun serverTime(tag: String?): Long? {
        if (tag.isNullOrEmpty()) return null
        return try {
            Instant.parse(tag).toEpochMilli()
        } catch (_: Exception) {
            null
        }
    }

    fun iso(time: Long): String = ISO.format(Instant.ofEpochMilli(time))

    /** Comparación con comodines (* y ?) sin distinguir mayúsculas. */
    fun glob(pattern: String, text: String): Boolean {
        val p = Irc.lower(pattern)
        val t = Irc.lower(text)
        var pi = 0
        var ti = 0
        var star = -1
        var mark = 0
        while (ti < t.length) {
            if (pi < p.length && (p[pi] == '?' || p[pi] == t[ti])) {
                pi++
                ti++
            } else if (pi < p.length && p[pi] == '*') {
                star = pi++
                mark = ti
            } else if (star >= 0) {
                pi = star + 1
                ti = ++mark
            } else {
                return false
            }
        }
        while (pi < p.length && p[pi] == '*') pi++
        return pi == p.length
    }
}
