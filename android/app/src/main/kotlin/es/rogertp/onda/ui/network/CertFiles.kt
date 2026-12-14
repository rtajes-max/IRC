package es.rogertp.onda.ui.network

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import es.rogertp.onda.R
import es.rogertp.onda.core.cert.CertException
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Leer y escribir los archivos de certificados que el usuario elige con el selector de Android. Todo aquí es
 * bloqueante: se llama fuera del hilo de la interfaz. Los fallos salen como [CertException], con un texto que
 * se le puede enseñar tal cual.
 */
internal object CertFiles {
    /** Lo leído de los archivos elegidos: su texto y el nombre que se propone para el certificado. */
    class Picked(val texts: List<String>, val name: String)

    const val MAX_FILES = 8
    const val MAX_BYTES = 512 * 1024

    private val STORE = Regex("\\.(p12|pfx)$", RegexOption.IGNORE_CASE)

    /** El texto de los archivos elegidos: uno con todo, o el certificado y su clave por separado. */
    fun read(context: Context, uris: List<Uri>): Picked {
        fun bad(text: Int, vararg args: Any): Nothing = throw CertException(CertException.Code.FORMAT, context.getString(text, *args))
        if (uris.isEmpty() || uris.size > MAX_FILES) bad(R.string.cert_elige_archivos)
        val names = uris.map { displayName(context, it) }
        val texts = uris.mapIndexed { i, uri ->
            val base = names[i]
            val bytes = try {
                context.contentResolver.openInputStream(uri)?.use { firstBytes(it, MAX_BYTES + 1) }
            } catch (e: Exception) {
                null
            } ?: bad(R.string.cert_no_se_lee, base)
            if (bytes.size > MAX_BYTES) bad(R.string.cert_demasiado_grande, base)
            // Un PEM es texto ASCII; leído así, un archivo binario se reconoce sin estropearlo.
            val data = String(bytes, Charsets.ISO_8859_1)
            if (!data.contains("-----BEGIN ")) {
                // Un almacén PKCS#12 (.p12, .pfx) o un certificado en DER son binarios: aquí se leen los de texto (PEM).
                bad(if (STORE.containsMatchIn(base) || bytes.firstOrNull() == 0x30.toByte()) R.string.cert_no_pem_binario else R.string.cert_no_pem, base)
            }
            data
        }
        return Picked(texts, names.first().substringBeforeLast('.', names.first()))
    }

    /** Escribe [text] en el documento recién creado. Devuelve si se ha podido. */
    fun write(context: Context, uri: Uri, text: String): Boolean = try {
        val out = context.contentResolver.openOutputStream(uri, "wt")
        if (out == null) {
            false
        } else {
            out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            true
        }
    } catch (e: Exception) {
        false
    }

    /** Borra un documento que se ha quedado a medias (vacío), si el sitio donde está lo permite. */
    fun discard(context: Context, uri: Uri) {
        try {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        } catch (e: Exception) {
            // No se puede borrar: se queda como esté.
        }
    }

    /** Nombre de archivo para guardar un certificado: «onda-rogernet.pem». */
    fun fileName(certName: String): String {
        val clean = certName.replace(Regex("[^\\p{L}\\p{N}_.-]+"), "-").trim('-', '.').take(40)
        return "onda-${clean.ifEmpty { "certificado" }}.pem"
    }

    private fun displayName(context: Context, uri: Uri): String {
        val shown = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
            }
        }.getOrNull()
        // Sin barras ni saltos de línea: el nombre acaba en mensajes para el usuario.
        return (shown ?: uri.lastPathSegment ?: "").substringAfterLast('/').replace(Regex("\\s+"), " ").trim().take(80).ifEmpty { "archivo" }
    }

    private fun firstBytes(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (out.size() < limit) {
            val n = input.read(chunk, 0, minOf(chunk.size, limit - out.size()))
            if (n < 0) break
            out.write(chunk, 0, n)
        }
        return out.toByteArray()
    }
}
