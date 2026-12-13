package es.rogertp.onda.core.irc

/**
 * El ritmo al que se puede escribir a un servidor.
 *
 * Los servidores apuntan a cada persona un tiempo por cada línea que manda y dejan de atenderla si va muy por
 * delante; si entonces se le acumula demasiado texto sin atender, la expulsan («Excess Flood»). Aquí se lleva la
 * misma cuenta para no llegar nunca a eso: cada línea cuesta [base] milisegundos más [step] por cada [chunk]
 * bytes, y solo se escribe si con ella lo acumulado no pasa de [limit].
 */
class Pace(val base: Long, val step: Long, val chunk: Int, val limit: Long, val freeHistory: Int = 0) {
    fun cost(line: String): Long = base + if (chunk > 0) step * ((utf8(line) + 2) / chunk) else 0L

    private fun utf8(s: String): Int {
        var n = 0
        for (c in s) n += if (c.code < 0x80) 1 else if (c.code < 0x800) 2 else if (c.isSurrogate()) 2 else 3
        return n
    }

    companion object {
        /** Lo habitual (UnrealIRCd, Solanum, InspIRCd…): cinco líneas cortas seguidas y después una por segundo; las largas cuestan más. */
        val NORMAL = Pace(base = 1000, step = 1000, chunk = 90, limit = 5000)

        /** Los más estrictos (ircu y sus derivados, Bahamut, el de IRCnet): cuatro seguidas, luego dos segundos por línea, y muy poco margen para texto sin atender. */
        val STRICT = Pace(base = 2000, step = 1000, chunk = 120, limit = 9000)

        /**
         * Ergo (el servidor de RogerNet) no expulsa, solo retrasa: cinco líneas seguidas y después dos por segundo,
         * y las primeras peticiones de historial de cada conexión no cuentan, para ponerse al día deprisa.
         */
        val ERGO = Pace(base = 500, step = 0, chunk = 0, limit = 2500, freeHistory = 16)

        /** El ritmo que conviene según la versión con la que se presenta el servidor al conectar. */
        fun of(version: String): Pace {
            val v = version.lowercase()
            return when {
                v.startsWith("ergo") || v.startsWith("oragono") -> ERGO
                v.startsWith("u2.") || v.contains("ircu") || v.contains("nefarious") || v.startsWith("bahamut") -> STRICT
                // El servidor clásico (IRCnet) se presenta solo con el número: «2.11.2p3».
                v.startsWith("2.") && v.getOrNull(2)?.isDigit() == true -> STRICT
                else -> NORMAL
            }
        }
    }
}
