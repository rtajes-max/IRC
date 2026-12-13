package es.rogertp.onda.core.irc

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Descodifica una línea IRC. Casi todo llega en UTF-8, pero hay clientes antiguos que envían
 * Windows-1252/Latin-1 y una misma línea puede mezclar ambos (por ejemplo, un tema escrito con un
 * cliente viejo dentro de una respuesta del servidor). Se descodifica en UTF-8 cada secuencia válida
 * y como Windows-1252 cada byte suelto que no lo sea, en lugar de convertir la línea entera.
 */
object LineDecoder {
    /** Caracteres de Windows-1252 en el rango 0x80–0x9F (el resto coincide con Latin-1). */
    private const val CP1252 = "€\u0081‚ƒ„…†‡ˆ‰Š‹Œ\u008DŽ\u008F\u0090‘’“”•–—˜™š›œ\u009DžŸ"

    private fun strict(bytes: ByteArray, from: Int, len: Int): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, from, len))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

    fun decode(bytes: ByteArray, from: Int = 0, len: Int = bytes.size - from): String {
        strict(bytes, from, len)?.let { return it }
        val out = StringBuilder(len)
        var i = from
        val end = from + len
        while (i < end) {
            val b = bytes[i].toInt() and 0xff
            if (b < 0x80) {
                out.append(b.toChar())
                i++
                continue
            }
            val n = when {
                b in 0xf0..0xf4 -> 4
                b >= 0xe0 -> 3
                b in 0xc2..0xdf -> 2
                else -> 1
            }
            if (n > 1 && i + n <= end) {
                val s = strict(bytes, i, n)
                if (s != null) {
                    out.append(s)
                    i += n
                    continue
                }
            }
            out.append(if (b in 0x80..0x9f) CP1252[b - 0x80] else b.toChar())
            i++
        }
        return out.toString()
    }
}
