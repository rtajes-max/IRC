package es.rogertp.onda.core.text

/**
 * Acciones de operador sobre un canal, sin red: máscaras de veto, cambios de modo agrupados según
 * ISUPPORT (MODES), expulsiones de varios nicks según TARGMAX y el texto en castellano de un cambio de modo.
 */
data class ModeChange(val add: Boolean, val mode: Char, val arg: String? = null)

/** Grupos de CHANMODES: listas, con parámetro siempre, con parámetro al poner y sin parámetro. */
data class ModeGroups(val list: String = "beI", val always: String = "k", val onSet: String = "l", val flags: String = "imnpst") {
    companion object {
        fun parse(chanmodes: String?): ModeGroups {
            val p = (chanmodes ?: "beI,k,l,imnpst").split(',')
            return ModeGroups(p.getOrElse(0) { "beI" }, p.getOrElse(1) { "k" }, p.getOrElse(2) { "l" }, p.getOrElse(3) { "imnpst" })
        }
    }
}

/** Modos de prefijo y sus símbolos según ISUPPORT PREFIX («(qaohv)~&@%+»); por defecto «(ov)@+». */
data class PrefixInfo(val modes: String = "ov", val chars: String = "@+") {
    companion object {
        private val RE = Regex("^\\(([^)]*)\\)(.*)$")

        fun parse(prefix: String?): PrefixInfo {
            val m = RE.find(prefix ?: "") ?: return PrefixInfo()
            val (modes, chars) = m.destructured
            return if (modes.length == chars.length) PrefixInfo(modes, chars) else PrefixInfo()
        }
    }
}

object Modes {
    private val IP = Regex("^[\\d.]+$|:")
    private val MASK = Regex("[!@*?]")
    private val LAST_IP_PART = Regex("[^.:]+$")
    private val USER_MARK = Regex("^[~^=+-]")

    /** Máscara de veto al estilo de mIRC: 0 *!usuario@máquina … 4 *!*@*.dominio. Sin máquina conocida, nick!*@*. */
    fun banMask(nick: String, userhost: String?, type: Int = 2): String {
        if (userhost == null || !userhost.contains('@')) return "$nick!*@*"
        val user = userhost.substringBefore('@')
        val host = userhost.substringAfter('@')
        val bare = user.replace(USER_MARK, "")
        val isIp = IP.containsMatchIn(host)
        val parts = host.split('.')
        val domain = when {
            isIp -> host.replace(LAST_IP_PART, "*")
            parts.size > 2 -> "*." + parts.drop(1).joinToString(".")
            else -> host
        }
        return when (type) {
            0 -> "*!$user@$host"
            1 -> "*!*$bare@$host"
            3 -> "*!*$bare@$domain"
            4 -> "*!*@$domain"
            else -> "*!*@$host"
        }
    }

    /** ¿Es una máscara (lleva !, @ o comodines) y no un nick suelto? */
    fun isMask(s: String): Boolean = MASK.containsMatchIn(s)

    /** Cuántos cambios de modo con parámetro admite una línea MODE (ISUPPORT MODES; 3 si no lo dice). */
    fun modesPerLine(isupport: Map<String, String>): Int {
        val v = isupport["MODES"] ?: return 3
        if (v.isEmpty()) return 12
        val n = v.toIntOrNull() ?: return 3
        return if (n > 0) minOf(n, 12) else 3
    }

    /** Líneas MODE para aplicar el mismo cambio (p. ej. «+o») a varios parámetros, de `max` en `max`. */
    fun modeLines(chan: String, change: String, params: List<String>, max: Int = 3): List<String> {
        val sign = if (change.startsWith("-")) '-' else '+'
        val letter = change.trimStart('+', '-').take(1)
        val list = params.filter { it.isNotEmpty() }
        return list.chunked(maxOf(1, max)).map { part -> "MODE $chan $sign${letter.repeat(part.size)} ${part.joinToString(" ")}" }
    }

    /** Cuántos destinos admite un comando según ISUPPORT TARGMAX («KICK:4», «KICK:» = sin límite). */
    fun targetsPerCommand(isupport: Map<String, String>, command: String): Int {
        val t = isupport["TARGMAX"] ?: return 1
        for (part in t.split(',')) {
            val cmd = part.substringBefore(':')
            if (!cmd.equals(command, ignoreCase = true)) continue
            val n = if (part.contains(':')) part.substringAfter(':') else ""
            if (n.isEmpty()) return 20
            val v = n.toIntOrNull() ?: return 1
            return if (v > 0) minOf(v, 20) else 1
        }
        return 1
    }

    /** Líneas KICK para expulsar a uno o varios nicks con el mismo motivo (sin motivo, el KICK va sin él). */
    fun kickLines(chan: String, nicks: List<String>, reason: String = "", max: Int = 1): List<String> {
        val tail = if (reason.isBlank()) "" else " :${reason.trim()}"
        return nicks.filter { it.isNotEmpty() }.chunked(maxOf(1, max)).map { "KICK $chan ${it.joinToString(",")}$tail" }
    }

    /** Separa una línea MODE de canal en cambios sueltos, sabiendo qué modos llevan parámetro. */
    fun parseChanges(modes: String, args: List<String>, groups: ModeGroups, prefixModes: String): List<ModeChange> {
        val out = ArrayList<ModeChange>()
        var add = true
        var ai = 0
        for (m in modes) {
            when {
                m == '+' -> add = true
                m == '-' -> add = false
                m in prefixModes || m in groups.list || m in groups.always || (add && m in groups.onSet) ->
                    out.add(ModeChange(add, m, args.getOrNull(ai++)))
                else -> out.add(ModeChange(add, m))
            }
        }
        return out
    }

    /** Nombre de cada rango de prefijo, con su artículo para «quitar el/la …». */
    private val RANKS = mapOf(
        'q' to ("fundador" to "el rango de fundador"),
        'a' to ("admin" to "el admin"),
        'o' to ("op" to "el op"),
        'h' to ("medio op" to "el medio op"),
        'v' to ("voz" to "la voz"),
    )

    /** Frases de los modos de canal, en tercera persona: (al poner, al quitar). */
    private fun flag(mode: Char, add: Boolean, arg: String?): String? = when (mode) {
        't' -> if (add) "reserva el tema a los operadores" else "deja que cualquiera cambie el tema"
        'n' -> if (add) "cierra el canal a mensajes de fuera" else "abre el canal a mensajes de fuera"
        'm' -> if (add) "modera el canal (solo hablan op y voz)" else "quita la moderación del canal"
        'i' -> if (add) "pone el canal solo por invitación" else "quita el «solo por invitación»"
        's' -> if (add) "hace el canal secreto" else "quita el secreto del canal"
        'p' -> if (add) "hace el canal privado" else "quita el privado del canal"
        'k' -> if (add) (if (arg != null && arg != "*") "pone la clave «$arg»" else "pone una clave") else "quita la clave"
        'l' -> if (add) "limita el canal a ${arg ?: "?"} usuarios" else "quita el límite de usuarios"
        'C' -> if (add) "prohíbe los CTCP al canal" else "permite los CTCP al canal"
        'c' -> if (add) "prohíbe los colores" else "permite los colores"
        else -> null
    }

    /** Frases de las listas de máscaras: (poner, quitar). */
    private val LISTS = mapOf(
        'b' to ("veta a" to "quita el veto a"),
        'e' to ("añade una excepción de veto para" to "quita la excepción de veto de"),
        'I' to ("añade una invitación permanente para" to "quita la invitación permanente de"),
        'q' to ("silencia a" to "quita el silencio a"),
    )

    fun enumerate(xs: List<String>): String =
        if (xs.size < 2) xs.joinToString("") else xs.dropLast(1).joinToString(", ") + " y " + xs.last()

    private val FIRST_WORD = Regex("^(\\S+)")
    private val NO_SIGN = Regex("^([^+-])")

    /**
     * Un cambio de modo de canal en castellano llano: «luis da op a ana y pepe (+oo)», «luis te quita el op:
     * ya no eres operador (-o)», «Vetas a *!*@host (+b)». Los cambios seguidos del mismo tipo se agrupan; los
     * modos desconocidos salen como «pone +X arg». Al final, entre paréntesis, los modos tal cual.
     */
    fun describe(
        setter: String,
        modes: String,
        args: List<String>,
        isMe: (String) -> Boolean,
        groups: ModeGroups = ModeGroups(),
        prefixModes: String = "ov",
    ): String {
        val changes = parseChanges(modes, args, groups, prefixModes)
        val byMe = isMe(setter)
        val clauses = ArrayList<String>()
        var i = 0
        while (i < changes.size) {
            val ch = changes[i]
            val isRank = ch.mode in prefixModes && ch.arg != null
            val isList = !isRank && ch.mode in groups.list && ch.arg != null
            if (isRank && isMe(ch.arg!!)) {
                val (name, art) = RANKS[ch.mode] ?: ("+${ch.mode}" to "el +${ch.mode}")
                val self = if (byMe) (if (ch.add) "te das $name" else "te quitas $art") else if (ch.add) "te da $name" else "te quita $art"
                val tail = if (ch.mode == 'o') (if (ch.add) ": ya eres operador" else ": ya no eres operador") else ""
                clauses.add(self + tail)
                i++
                continue
            }
            if (isRank || isList) {
                val who = arrayListOf(ch.arg!!)
                var j = i + 1
                while (j < changes.size) {
                    val n = changes[j]
                    if (n.mode != ch.mode || n.add != ch.add || n.arg == null || (isRank && isMe(n.arg))) break
                    who.add(n.arg)
                    j++
                }
                if (isRank) {
                    val (name, art) = RANKS[ch.mode] ?: ("+${ch.mode}" to "el +${ch.mode}")
                    clauses.add(if (ch.add) "da $name a ${enumerate(who)}" else "quita $art a ${enumerate(who)}")
                } else {
                    val (put, take) = LISTS[ch.mode] ?: ("pone +${ch.mode}" to "quita +${ch.mode}")
                    clauses.add("${if (ch.add) put else take} ${enumerate(who)}")
                }
                i = j
                continue
            }
            clauses.add(
                flag(ch.mode, ch.add, ch.arg)
                    ?: "${if (ch.add) "pone" else "quita"} ${if (ch.add) "+" else "-"}${ch.mode}${if (ch.arg.isNullOrEmpty()) "" else " " + ch.arg}",
            )
            i++
        }
        val raw = "(" + modes.replace(NO_SIGN, "+$1") + ")"
        if (clauses.isEmpty()) return "$setter cambia los modos $raw"
        // En segunda persona si los cambia uno mismo: «da» → «das», «pone» → «pones»…
        val body = enumerate(clauses.map { c -> if (byMe && !c.startsWith("te ")) c.replace(FIRST_WORD, "$1s") else c })
        return if (byMe) body.replaceFirstChar { it.uppercase() } + " " + raw else "$setter $body $raw"
    }
}
