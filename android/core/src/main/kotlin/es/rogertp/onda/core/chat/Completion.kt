package es.rogertp.onda.core.chat

import es.rogertp.onda.core.irc.Irc

/** Ayuda de un comando «/» para las sugerencias al escribir. */
data class CommandHelp(val name: String, val args: String, val help: String)

/** Sugerencias al escribir: apodos del canal y comandos. */
object Completion {
    val COMMANDS = listOf(
        CommandHelp("me", "acción", "Cuenta lo que haces: «/me saluda»"),
        CommandHelp("join", "#canal", "Entra en un canal"),
        CommandHelp("part", "[motivo]", "Sale de este canal"),
        CommandHelp("msg", "apodo mensaje", "Envía un mensaje privado"),
        CommandHelp("query", "apodo", "Abre un chat privado"),
        CommandHelp("nick", "apodo", "Cambia tu apodo"),
        CommandHelp("away", "[mensaje]", "Te marca como ausente"),
        CommandHelp("back", "", "Dejas de estar ausente"),
        CommandHelp("whois", "apodo", "Muestra información de alguien"),
        CommandHelp("topic", "[texto]", "Muestra o cambia el tema del canal"),
        CommandHelp("op", "apodo", "Da operador a alguien"),
        CommandHelp("deop", "apodo", "Quita el operador a alguien"),
        CommandHelp("voice", "apodo", "Da voz a alguien"),
        CommandHelp("devoice", "apodo", "Quita la voz a alguien"),
        CommandHelp("kick", "apodo [motivo]", "Expulsa a alguien del canal"),
        CommandHelp("ban", "apodo", "Veta a alguien en el canal"),
        CommandHelp("unban", "máscara", "Quita un veto"),
        CommandHelp("kickban", "apodo [motivo]", "Veta y expulsa"),
        CommandHelp("invite", "apodo", "Invita a alguien a este canal"),
        CommandHelp("ignore", "apodo", "Deja de ver los mensajes de alguien"),
        CommandHelp("unignore", "apodo", "Vuelve a ver sus mensajes"),
        CommandHelp("notice", "destino mensaje", "Envía un aviso"),
        CommandHelp("mode", "modos", "Cambia los modos del canal"),
        CommandHelp("list", "", "Pide la lista de canales"),
        CommandHelp("quit", "[mensaje]", "Desconecta de esta red"),
        CommandHelp("raw", "orden", "Envía una orden tal cual al servidor"),
    )

    /** El trozo de texto que se va a completar y sus opciones. */
    data class Result(val start: Int, val end: Int, val nicks: List<String> = emptyList(), val commands: List<CommandHelp> = emptyList()) {
        val isEmpty: Boolean get() = nicks.isEmpty() && commands.isEmpty()
    }

    /**
     * Qué sugerir con el cursor en `cursor`: comandos si la línea empieza por «/» y aún no hay espacio; apodos
     * si la palabra bajo el cursor tiene al menos dos letras (o empieza por «@»). Primero quien ha hablado hace poco.
     */
    fun suggest(text: String, cursor: Int, users: List<String>, recent: List<String> = emptyList(), limit: Int = 8): Result? {
        if (cursor < 0 || cursor > text.length) return null
        var start = cursor
        while (start > 0 && !text[start - 1].isWhitespace()) start--
        val word = text.substring(start, cursor)
        if (start == 0 && word.startsWith("/")) {
            if (word.startsWith("//")) return null
            val q = word.drop(1).lowercase()
            val exact = COMMANDS.any { it.name == q }
            val list = COMMANDS.filter { it.name.startsWith(q) }
            return if (list.isEmpty() || (exact && list.size == 1)) null else Result(0, cursor, commands = list.take(limit))
        }
        val at = word.startsWith("@")
        val q = Irc.lower(if (at) word.drop(1) else word)
        if (q.length < (if (at) 0 else 2)) return null
        if (!at && text.startsWith("/") && start == 0) return null
        val order = HashMap<String, Int>()
        recent.forEachIndexed { i, n -> order.putIfAbsent(Irc.lower(n), i) }
        val matches = users.asSequence()
            .filter { Irc.lower(it).startsWith(q) && Irc.lower(it) != q }
            .sortedWith(compareBy<String>({ order[Irc.lower(it)] ?: Int.MAX_VALUE }, { it.lowercase() }))
            .take(limit)
            .toList()
        return if (matches.isEmpty()) null else Result(start, cursor, nicks = matches)
    }

    /** Sustituye la palabra por el apodo elegido. Devuelve el texto nuevo y dónde queda el cursor. */
    fun applyNick(text: String, r: Result, nick: String): Pair<String, Int> {
        val suffix = if (r.start == 0) ": " else " "
        val out = text.substring(0, r.start) + nick + suffix + text.substring(r.end).trimStart()
        return out to (r.start + nick.length + suffix.length)
    }

    fun applyCommand(text: String, r: Result, cmd: CommandHelp): Pair<String, Int> {
        val head = "/${cmd.name} "
        val out = head + text.substring(r.end).trimStart()
        return out to head.length
    }
}
