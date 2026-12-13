package es.rogertp.onda.core.irc

/** Un mensaje IRC ya analizado (RFC 1459/2812 + etiquetas IRCv3). */
data class IrcMessage(
    val tags: Map<String, String> = emptyMap(),
    val prefix: String = "",
    val nick: String = "",
    val user: String = "",
    val host: String = "",
    val command: String,
    val params: List<String> = emptyList(),
    val raw: String = "",
) {
    /** Parámetro `i`, o cadena vacía si no existe. */
    fun param(i: Int): String = params.getOrElse(i) { "" }

    val last: String get() = params.lastOrNull() ?: ""

    /** La matrícula que el servidor le pone al mensaje (vacía si no la trae). */
    val msgid: String get() = tags["msgid"] ?: ""
}

object Irc {
    fun unescapeTag(v: String): String {
        if (v.indexOf('\\') == -1) return v
        val out = StringBuilder(v.length)
        var i = 0
        while (i < v.length) {
            val c = v[i]
            if (c == '\\') {
                i++
                if (i < v.length) {
                    out.append(
                        when (v[i]) {
                            ':' -> ';'
                            's' -> ' '
                            '\\' -> '\\'
                            'r' -> '\r'
                            'n' -> '\n'
                            else -> v[i]
                        },
                    )
                }
            } else {
                out.append(c)
            }
            i++
        }
        return out.toString()
    }

    fun escapeTag(v: String): String {
        val out = StringBuilder(v.length + 8)
        for (c in v) {
            when (c) {
                '\\' -> out.append("\\\\")
                ';' -> out.append("\\:")
                ' ' -> out.append("\\s")
                '\r' -> out.append("\\r")
                '\n' -> out.append("\\n")
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    private fun skipSpaces(s: String, from: Int): Int {
        var i = from
        while (i < s.length && s[i] == ' ') i++
        return i
    }

    /** Analiza una línea. Devuelve null si no es un mensaje válido. */
    fun parse(line: String): IrcMessage? {
        val raw = line.trimEnd('\r', '\n')
        var pos = 0
        var tags: MutableMap<String, String>? = null
        var prefix = ""
        var nick = ""
        var user = ""
        var host = ""

        if (raw.startsWith("@")) {
            val sp = raw.indexOf(' ')
            if (sp == -1) return null
            tags = LinkedHashMap()
            for (part in raw.substring(1, sp).split(';')) {
                if (part.isEmpty()) continue
                val eq = part.indexOf('=')
                if (eq == -1) tags[part] = "" else tags[part.substring(0, eq)] = unescapeTag(part.substring(eq + 1))
            }
            pos = skipSpaces(raw, sp + 1)
        }

        if (pos < raw.length && raw[pos] == ':') {
            val sp = raw.indexOf(' ', pos)
            if (sp == -1) return null
            prefix = raw.substring(pos + 1, sp)
            val bang = prefix.indexOf('!')
            val at = prefix.indexOf('@')
            if (bang != -1 && at > bang) {
                nick = prefix.substring(0, bang)
                user = prefix.substring(bang + 1, at)
                host = prefix.substring(at + 1)
            } else if (at != -1) {
                nick = prefix.substring(0, at)
                host = prefix.substring(at + 1)
            } else {
                nick = prefix
            }
            pos = skipSpaces(raw, sp + 1)
        }

        val params = ArrayList<String>(8)
        while (pos < raw.length) {
            if (raw[pos] == ':') {
                params.add(raw.substring(pos + 1))
                break
            }
            val sp = raw.indexOf(' ', pos)
            if (sp == -1) {
                params.add(raw.substring(pos))
                break
            }
            params.add(raw.substring(pos, sp))
            pos = skipSpaces(raw, sp + 1)
        }
        if (params.isEmpty() || params[0].isEmpty()) return null
        val command = params.removeAt(0).uppercase()
        return IrcMessage(tags ?: emptyMap(), prefix, nick, user, host, command, params, raw)
    }

    /** Construye una línea IRC. El último parámetro se envía como «trailing» si hace falta. */
    fun format(command: String, params: List<String> = emptyList(), tags: Map<String, String> = emptyMap()): String {
        val out = StringBuilder()
        if (tags.isNotEmpty()) {
            out.append('@')
            var first = true
            for ((k, v) in tags) {
                if (!first) out.append(';')
                first = false
                out.append(k)
                if (v.isNotEmpty()) out.append('=').append(escapeTag(v))
            }
            out.append(' ')
        }
        out.append(command)
        params.forEachIndexed { i, p ->
            val last = i == params.size - 1
            if (last && (p.isEmpty() || p.contains(' ') || p.startsWith(":"))) out.append(" :").append(p) else out.append(' ').append(p)
        }
        return out.toString()
    }

    /** Comparación de nicks y canales sin distinguir mayúsculas (rfc1459). */
    fun lower(s: String): String {
        var changed = false
        val out = CharArray(s.length)
        for (i in s.indices) {
            val c = s[i]
            val l = when (c) {
                '[' -> '{'
                ']' -> '}'
                '\\' -> '|'
                '~' -> '^'
                else -> c.lowercaseChar()
            }
            if (l != c) changed = true
            out[i] = l
        }
        return if (changed) String(out) else s
    }

    /** Quita saltos de línea para que nunca se pueda inyectar una segunda orden. */
    fun oneLine(s: String): String {
        val i = s.indexOfFirst { it == '\r' || it == '\n' }
        return if (i == -1) s else s.substring(0, i)
    }
}
