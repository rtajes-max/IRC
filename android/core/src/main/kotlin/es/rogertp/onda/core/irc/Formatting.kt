package es.rogertp.onda.core.irc

/** Un tramo de texto con el formato de mIRC que le corresponde. */
data class Segment(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val mono: Boolean = false,
    val reverse: Boolean = false,
    /** Índice en la paleta de mIRC (0–15) o -1 si no hay color. */
    val fg: Int = -1,
    val bg: Int = -1,
) {
    val plain: Boolean get() = !bold && !italic && !underline && !strike && !mono && !reverse && fg == -1 && bg == -1
}

/** Códigos de formato de mIRC: negrita, color, cursiva, subrayado, inverso, etc. */
object Formatting {
    /** Paleta clásica de 16 colores de mIRC (RGB). */
    val MIRC_COLORS = intArrayOf(
        0xffffff, 0x000000, 0x00007f, 0x009300, 0xff0000, 0x7f0000, 0x9c009c, 0xfc7f00,
        0xffff00, 0x00fc00, 0x009393, 0x00ffff, 0x0000fc, 0xff00ff, 0x7f7f7f, 0xd2d2d2,
    )

    private const val B = '\u0002'
    private const val C = '\u0003'
    private const val HEX = '\u0004'
    private const val I = '\u001d'
    private const val U = '\u001f'
    private const val S = '\u001e'
    private const val M = '\u0011'
    private const val R = '\u0016'
    private const val O = '\u000f'

    fun hasCodes(input: String): Boolean = input.any { it == B || it == C || it == HEX || it == I || it == U || it == S || it == M || it == R || it == O }

    private fun color(n: Int): Int = if (n in 0..15) n else -1

    fun parse(input: String): List<Segment> {
        if (!hasCodes(input)) return if (input.isEmpty()) emptyList() else listOf(Segment(input))
        val out = ArrayList<Segment>()
        var st = Segment("")
        val buf = StringBuilder()
        fun flush() {
            if (buf.isNotEmpty()) out.add(st.copy(text = buf.toString()))
            buf.setLength(0)
        }
        var i = 0
        while (i < input.length) {
            when (val ch = input[i]) {
                B -> { flush(); st = st.copy(bold = !st.bold) }
                I -> { flush(); st = st.copy(italic = !st.italic) }
                U -> { flush(); st = st.copy(underline = !st.underline) }
                S -> { flush(); st = st.copy(strike = !st.strike) }
                M -> { flush(); st = st.copy(mono = !st.mono) }
                R -> { flush(); st = st.copy(reverse = !st.reverse) }
                O -> { flush(); st = Segment("") }
                C -> {
                    flush()
                    var j = i + 1
                    var fg = -1
                    var bg = -1
                    var digits = 0
                    while (j < input.length && digits < 2 && input[j].isAsciiDigit()) { j++; digits++ }
                    if (digits > 0) {
                        fg = input.substring(i + 1, j).toInt()
                        if (j + 1 < input.length && input[j] == ',' && input[j + 1].isAsciiDigit()) {
                            var k = j + 1
                            var d2 = 0
                            while (k < input.length && d2 < 2 && input[k].isAsciiDigit()) { k++; d2++ }
                            bg = input.substring(j + 1, k).toInt()
                            j = k
                        }
                        st = if (bg != -1) st.copy(fg = color(fg), bg = color(bg)) else st.copy(fg = color(fg))
                        i = j - 1
                    } else {
                        st = st.copy(fg = -1, bg = -1)
                    }
                }
                HEX -> {
                    // Color en hexadecimal (\x04RRGGBB[,RRGGBB]): no se pinta, pero tampoco debe verse el código.
                    flush()
                    var j = i + 1
                    if (isHex6(input, j)) {
                        j += 6
                        if (j < input.length && input[j] == ',' && isHex6(input, j + 1)) j += 7
                    }
                    i = j - 1
                }
                else -> buf.append(ch)
            }
            i++
        }
        flush()
        return out
    }

    private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

    private fun isHex6(s: String, from: Int): Boolean {
        if (from + 6 > s.length) return false
        for (k in from until from + 6) {
            val c = s[k]
            if (!(c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F')) return false
        }
        return true
    }

    /** El texto sin ningún código de formato. */
    fun strip(input: String): String {
        if (!hasCodes(input)) return input
        val sb = StringBuilder(input.length)
        for (seg in parse(input)) sb.append(seg.text)
        return sb.toString()
    }
}
