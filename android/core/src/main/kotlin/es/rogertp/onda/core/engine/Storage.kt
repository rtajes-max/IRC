package es.rogertp.onda.core.engine

import es.rogertp.onda.core.model.BufferId
import java.io.File
import java.io.IOException

/** Dónde se guardan la configuración y el historial de cada chat. Todo es bloqueante: se usa desde un hilo de disco. */
interface Storage {
    fun read(name: String): String?

    fun write(name: String, text: String)

    /** Las últimas [max] líneas guardadas de un chat (una cadena JSON por línea), de más antigua a más nueva. */
    fun readLines(buffer: BufferId, max: Int): List<String>

    fun appendLines(buffer: BufferId, lines: List<String>)

    fun deleteLines(buffer: BufferId)

    fun deleteNetwork(network: String)
}

/** Almacenamiento en memoria, para pruebas. */
class MemoryStorage : Storage {
    val files = HashMap<String, String>()
    val lines = HashMap<BufferId, MutableList<String>>()

    @Synchronized
    override fun read(name: String): String? = files[name]

    @Synchronized
    override fun write(name: String, text: String) {
        files[name] = text
    }

    @Synchronized
    override fun readLines(buffer: BufferId, max: Int): List<String> = lines[buffer]?.takeLast(max) ?: emptyList()

    @Synchronized
    override fun appendLines(buffer: BufferId, lines: List<String>) {
        this.lines.getOrPut(buffer) { ArrayList() }.addAll(lines)
    }

    @Synchronized
    override fun deleteLines(buffer: BufferId) {
        lines.remove(buffer)
    }

    @Synchronized
    override fun deleteNetwork(network: String) {
        lines.keys.removeAll { it.network == network }
    }
}

/**
 * Almacenamiento en una carpeta: `nombre` para los ficheros sueltos y `historial/<red>/<chat>.jsonl` para las líneas.
 * Los ficheros sueltos se escriben primero en un temporal y luego se renombran, para no dejarlos a medias.
 */
class FileStorage(private val dir: File) : Storage {
    private fun history(buffer: BufferId): File = File(File(File(dir, "historial"), safe(buffer.network)), safe(buffer.key) + ".jsonl")

    override fun read(name: String): String? {
        val f = File(dir, name)
        return try {
            if (f.isFile) f.readText(Charsets.UTF_8) else null
        } catch (_: IOException) {
            null
        }
    }

    override fun write(name: String, text: String) {
        try {
            dir.mkdirs()
            val target = File(dir, name)
            val tmp = File(dir, "$name.tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: IOException) {
        }
    }

    override fun readLines(buffer: BufferId, max: Int): List<String> {
        val f = history(buffer)
        return try {
            if (!f.isFile) return emptyList()
            val all = f.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
            if (all.size > max * 3) {
                val kept = all.takeLast(max)
                f.writeText(kept.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
                kept
            } else {
                all.takeLast(max)
            }
        } catch (_: IOException) {
            emptyList()
        }
    }

    override fun appendLines(buffer: BufferId, lines: List<String>) {
        if (lines.isEmpty()) return
        try {
            val f = history(buffer)
            f.parentFile?.mkdirs()
            f.appendText(lines.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
        } catch (_: IOException) {
        }
    }

    override fun deleteLines(buffer: BufferId) {
        runCatching { history(buffer).delete() }
    }

    override fun deleteNetwork(network: String) {
        runCatching { File(File(dir, "historial"), safe(network)).deleteRecursively() }
    }

    companion object {
        /** Nombre de fichero seguro para cualquier nombre de canal o nick. */
        fun safe(name: String): String {
            val s = StringBuilder()
            for (b in name.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt().toChar()
                if (c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_') s.append(c)
                else s.append('%').append("0123456789abcdef"[(b.toInt() shr 4) and 15]).append("0123456789abcdef"[b.toInt() and 15])
            }
            return s.toString().take(120).ifEmpty { "_" }
        }
    }
}
