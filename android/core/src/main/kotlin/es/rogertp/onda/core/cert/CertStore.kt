package es.rogertp.onda.core.cert

import es.rogertp.onda.core.engine.Storage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Cifra lo que no debe quedar legible en disco (contraseñas y claves de certificados) con una clave que guarda el
 * propio dispositivo. En Android es su almacén de claves; en las pruebas, uno de mentira.
 */
interface SecretBox {
    /** El texto cifrado, o null si ahora mismo no se puede cifrar (entonces se guarda tal cual). */
    fun seal(plain: String): String?

    /** El texto original, o null si no se puede abrir (otro dispositivo, o la clave del sistema ya no está). */
    fun open(sealed: String): String?
}

/** Cómo se marcan en disco los textos cifrados con una [SecretBox]. */
object Secrets {
    const val PREFIX = "enc:v1:"

    /** [plain] cifrado y marcado; tal cual si está vacío o no hay con qué cifrar. */
    fun seal(box: SecretBox?, plain: String): String {
        if (plain.isEmpty() || box == null) return plain
        return box.seal(plain)?.let { PREFIX + it } ?: plain
    }

    /** El texto que hay en [stored]; null si está cifrado y no se puede abrir. */
    fun open(box: SecretBox?, stored: String): String? = if (!stored.startsWith(PREFIX)) stored else box?.open(stored.substring(PREFIX.length))
}

/** Lo que la interfaz ve de un certificado guardado: nunca su clave. */
data class CertInfo(
    /** Huella SHA-256: es también su identificador, y lo que guardan las redes que lo usan. */
    val fp: String,
    /** Huella de la clave pública (la que UnrealIRCd llama `spkifp`). */
    val spki: String,
    /** Nombre para reconocerlo en la lista. */
    val name: String,
    val expires: Long,
    val created: Long,
    val keyType: String,
    /** Su clave se guardó cifrada y ahora no se puede abrir: no se puede usar hasta importarlo otra vez. */
    val locked: Boolean = false,
)

/**
 * Los certificados de cliente guardados, con sus claves. Van aparte de la configuración: la clave privada no sale
 * de aquí más que para conectar o para exportarla a petición del usuario, y en disco queda cifrada cuando el
 * dispositivo ofrece con qué. Se puede usar desde cualquier hilo; leer y escribir es bloqueante.
 */
class CertStore(private val storage: Storage, private val secrets: SecretBox? = null, private val clock: () -> Long = System::currentTimeMillis) {
    @Serializable
    private data class Saved(val certs: List<Entry> = emptyList())

    @Serializable
    private data class Entry(val fp: String = "", val name: String = "", val created: Long = 0, val cert: String = "", val key: String = "")

    /** [key] vacía si no se ha podido descifrar: entonces [sealed] conserva lo que había en disco, por si vuelve a poder abrirse. */
    private class Stored(val info: CertInfo, val cert: String, val key: String, val sealed: String?)

    private val json = Json { ignoreUnknownKeys = true }
    private val items = ArrayList<Stored>()
    private var loaded = false
    private val _certs = MutableStateFlow<List<CertInfo>>(emptyList())

    /** Los certificados guardados, para enseñarlos. */
    val certs: StateFlow<List<CertInfo>> get() = _certs

    /** Lee lo guardado (solo la primera vez). */
    @Synchronized
    fun load() {
        if (loaded) return
        loaded = true
        val saved = storage.read(FILE)?.let { runCatching { json.decodeFromString<Saved>(it) }.getOrNull() } ?: return
        for (e in saved.certs) {
            val d = runCatching { Certs.details(e.cert) }.getOrNull() ?: continue
            if (items.any { it.info.fp == d.fingerprint }) continue
            val key = Secrets.open(secrets, e.key)
            val info = CertInfo(d.fingerprint, d.spki, cleanName(e.name).ifEmpty { d.subject.ifEmpty { DEFAULT_NAME } }, d.expires, e.created, d.keyType, locked = key.isNullOrEmpty())
            items.add(Stored(info, e.cert, key ?: "", if (key == null) e.key else null))
        }
        publish()
    }

    private fun publish() {
        _certs.value = items.map { it.info }
    }

    private fun save() {
        val saved = Saved(items.map { Entry(it.info.fp, it.info.name, it.info.created, it.cert, it.sealed ?: Secrets.seal(secrets, it.key)) })
        storage.write(FILE, json.encodeToString(Saved.serializer(), saved))
    }

    private fun cleanName(name: String): String = name.replace(SPACES, " ").trim().take(60)

    @Synchronized
    private fun add(id: CertPair, name: String): CertInfo {
        load()
        val d = Certs.details(id.cert)
        val old = items.indexOfFirst { it.info.fp == d.fingerprint }
        val label = if (old >= 0) items[old].info.name else cleanName(name).ifEmpty { d.subject.ifEmpty { DEFAULT_NAME } }
        val info = CertInfo(d.fingerprint, d.spki, label, d.expires, if (old >= 0) items[old].info.created else clock(), d.keyType)
        // Importar otra vez el mismo certificado no lo duplica (y devuelve la clave a uno que no se podía abrir).
        val entry = Stored(info, id.cert, id.key, null)
        if (old >= 0) items[old] = entry else items.add(entry)
        save()
        publish()
        return info
    }

    /** Crea un certificado nuevo (con su clave) y lo guarda. [name] es solo para reconocerlo en la lista. */
    fun create(name: String): CertInfo = add(Certs.generateIdentity(), name)

    /**
     * Guarda un certificado traído de fuera: el texto de uno o varios archivos PEM que, entre todos, traen el
     * certificado y su clave. Lanza [CertException] si falta algo, no casan o la clave pide contraseña.
     */
    fun import(texts: List<String>, name: String, passphrase: String? = null): CertInfo = add(Certs.importIdentity(texts, passphrase), name)

    /** El certificado y su clave en un solo texto PEM, para llevarlo a otro dispositivo; con contraseña, la clave va cifrada. */
    fun export(fp: String, passphrase: String? = null): String {
        val id = identity(fp) ?: throw CertException(CertException.Code.NO_KEY, "Ese certificado no está guardado o su clave no se puede abrir en este dispositivo.")
        return Certs.exportIdentity(id, passphrase)
    }

    /** Borra un certificado guardado. Devuelve si estaba. (Quitarlo de las redes que lo usaban es cosa del motor.) */
    @Synchronized
    fun remove(fp: String): Boolean {
        load()
        if (!items.removeAll { it.info.fp == fp }) return false
        save()
        publish()
        return true
    }

    @Synchronized
    fun info(fp: String): CertInfo? {
        load()
        return items.firstOrNull { it.info.fp == fp }?.info
    }

    /** El certificado y la clave con esa huella, si están guardados y la clave se puede usar. */
    @Synchronized
    fun identity(fp: String): CertPair? {
        if (fp.isEmpty()) return null
        load()
        val s = items.firstOrNull { it.info.fp == fp } ?: return null
        return if (s.key.isEmpty()) null else CertPair(s.cert, s.key)
    }

    companion object {
        const val FILE = "certificados.json"
        private const val DEFAULT_NAME = "Certificado"
        private val SPACES = Regex("\\s+")
    }
}
