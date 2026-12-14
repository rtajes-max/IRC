package es.rogertp.onda.core.cert

import es.rogertp.onda.core.net.ClientIdentity
import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECKey
import java.security.interfaces.RSAKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * Certificados de cliente. Con uno, el servidor reconoce a quien se conecta por la propia conexión cifrada, sin
 * contraseña: así se identifican los operadores de red (su bloque de operador lleva la huella del certificado) y
 * también se puede iniciar sesión en una cuenta (SASL EXTERNAL).
 *
 * Aquí se crean (autofirmados, que es lo habitual en IRC: el servidor solo mira la huella), se leen de un archivo
 * PEM —el formato de Onda para escritorio, mIRC, HexChat, irssi y de las guías de las redes— y se vuelven a
 * escribir. Solo usa lo que traen tanto Android como Java, sin bibliotecas añadidas.
 */

/** Un certificado con su clave privada, los dos en PEM. */
class CertPair(
    /** El certificado (y detrás, si los trae, los intermedios que lo acompañan). */
    val cert: String,
    /** La clave privada (PKCS#8, sin cifrar). */
    val key: String,
) {
    // Nunca debe acabar en un registro ni en un mensaje de error.
    override fun toString(): String = "CertPair(…)"
}

/** Lo que se puede enseñar de un certificado. */
data class CertDetails(
    /** Huella SHA-256 en hexadecimal y minúsculas, sin separadores: lo que se le da a quien administra el servidor. */
    val fingerprint: String,
    /**
     * Huella de la clave pública (SHA-256 de su SPKI, en base64). Algunos servidores la admiten en lugar de la
     * anterior (UnrealIRCd la llama `spkifp`): no cambia si el certificado se renueva con la misma clave.
     */
    val spki: String,
    /** Nombre que lleva dentro (CN). */
    val subject: String,
    /** Cuándo caduca (ms). */
    val expires: Long,
    /** «ECDSA P-256», «RSA 2048»… */
    val keyType: String,
)

class CertException(val code: Code, message: String) : Exception(message) {
    enum class Code {
        /** El archivo no trae ningún certificado. */
        NO_CERT,

        /** Trae el certificado pero no su clave privada. */
        NO_KEY,

        /** La clave está protegida y hace falta su contraseña. */
        PROTECTED,

        /** La contraseña de la clave no es esa. */
        WRONG_PASSWORD,

        /** La clave no es la de ese certificado. */
        MISMATCH,

        /** No es un PEM, o es un tipo de clave que no sirve para conectar. */
        FORMAT,
    }
}

// ───────────────────────── DER ─────────────────────────

/** Lo imprescindible de DER (la codificación de los certificados) para escribir uno y para leer una clave. */
internal object Der {
    val NULL = byteArrayOf(0x05, 0x00)

    fun tlv(tag: Int, content: ByteArray): ByteArray {
        val n = content.size
        val head = when {
            n < 0x80 -> byteArrayOf(tag.toByte(), n.toByte())
            n < 0x100 -> byteArrayOf(tag.toByte(), 0x81.toByte(), n.toByte())
            n < 0x10000 -> byteArrayOf(tag.toByte(), 0x82.toByte(), (n shr 8).toByte(), n.toByte())
            else -> byteArrayOf(tag.toByte(), 0x83.toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
        }
        return head + content
    }

    fun concat(items: Array<out ByteArray>): ByteArray {
        val out = ByteArray(items.sumOf { it.size })
        var at = 0
        for (i in items) {
            System.arraycopy(i, 0, out, at, i.size)
            at += i.size
        }
        return out
    }

    fun seq(vararg items: ByteArray): ByteArray = tlv(0x30, concat(items))

    fun set(vararg items: ByteArray): ByteArray = tlv(0x31, concat(items))

    fun octets(b: ByteArray): ByteArray = tlv(0x04, b)

    fun utf8(s: String): ByteArray = tlv(0x0c, s.toByteArray(Charsets.UTF_8))

    fun bits(b: ByteArray): ByteArray = tlv(0x03, byteArrayOf(0) + b)

    /** Entero: los bytes de [BigInteger] ya son los de DER (los mínimos, en complemento a dos). */
    fun int(v: BigInteger): ByteArray = tlv(0x02, v.toByteArray())

    fun int(v: Long): ByteArray = int(BigInteger.valueOf(v))

    fun oid(dotted: String): ByteArray {
        val arcs = dotted.split('.').map { it.toLong() }
        val out = ArrayList<Byte>()
        out.add((arcs[0] * 40 + arcs[1]).toByte())
        for (arc in arcs.drop(2)) {
            val chunk = ArrayList<Byte>()
            chunk.add((arc and 0x7f).toByte())
            var v = arc shr 7
            while (v > 0) {
                chunk.add(0, ((v and 0x7f) or 0x80).toByte())
                v = v shr 7
            }
            out.addAll(chunk)
        }
        return tlv(0x06, out.toByteArray())
    }

    /** El calendario de los certificados: el gregoriano, sea cual sea el del idioma del sistema (en alguno el año es otro). */
    fun utc(): Calendar = GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.ROOT)

    /** Fecha en el formato de los certificados: UTCTime hasta 2049 y GeneralizedTime desde 2050 (RFC 5280). */
    fun time(ms: Long): ByteArray {
        val c = utc()
        c.timeInMillis = ms
        fun p(v: Int) = v.toString().padStart(2, '0')
        val rest = p(c.get(Calendar.MONTH) + 1) + p(c.get(Calendar.DAY_OF_MONTH)) + p(c.get(Calendar.HOUR_OF_DAY)) + p(c.get(Calendar.MINUTE)) + p(c.get(Calendar.SECOND)) + "Z"
        val year = c.get(Calendar.YEAR)
        return if (year < 2050) tlv(0x17, (p(year % 100) + rest).toByteArray(Charsets.US_ASCII)) else tlv(0x18, (year.toString() + rest).toByteArray(Charsets.US_ASCII))
    }

    /** Un elemento leído: su etiqueta y dónde está su contenido dentro de [src]. */
    class Node(val tag: Int, private val src: ByteArray, private val head: Int, private val from: Int, val to: Int) {
        val content: ByteArray get() = src.copyOfRange(from, to)

        /** El elemento entero, con su etiqueta y su longitud. */
        val encoded: ByteArray get() = src.copyOfRange(head, to)

        fun children(): List<Node> {
            val out = ArrayList<Node>()
            var at = from
            while (at < to) {
                val n = read(src, at, to)
                out.add(n)
                at = n.to
            }
            return out
        }

        fun int(): BigInteger = BigInteger(content)

        fun oid(): String {
            val b = content
            require(tag == 0x06 && b.isNotEmpty()) { "DER" }
            val s = StringBuilder()
            s.append((b[0].toInt() and 0xff) / 40).append('.').append((b[0].toInt() and 0xff) % 40)
            var v = 0L
            for (i in 1 until b.size) {
                v = (v shl 7) or (b[i].toLong() and 0x7f)
                if (b[i].toInt() and 0x80 == 0) {
                    s.append('.').append(v)
                    v = 0
                }
            }
            return s.toString()
        }
    }

    /** Lee el elemento que empieza en [at]. Lanza [IllegalArgumentException] si aquello no es DER. */
    fun read(src: ByteArray, at: Int = 0, limit: Int = src.size): Node {
        require(at + 2 <= limit) { "DER" }
        val tag = src[at].toInt() and 0xff
        var len = src[at + 1].toInt() and 0xff
        var from = at + 2
        if (len and 0x80 != 0) {
            val count = len and 0x7f
            require(count in 1..4 && from + count <= limit) { "DER" }
            len = 0
            for (i in 0 until count) len = (len shl 8) or (src[from + i].toInt() and 0xff)
            from += count
        }
        require(len >= 0 && from + len <= limit) { "DER" }
        return Node(tag, src, at, from, from + len)
    }
}

private object Oid {
    const val COMMON_NAME = "2.5.4.3"
    const val ECDSA_SHA256 = "1.2.840.10045.4.3.2"
    const val EC_PUBLIC_KEY = "1.2.840.10045.2.1"
    const val RSA = "1.2.840.113549.1.1.1"
    const val RSA_PSS = "1.2.840.113549.1.1.10"
    const val ED25519 = "1.3.101.112"
    const val PBES2 = "1.2.840.113549.1.5.13"
    const val PBKDF2 = "1.2.840.113549.1.5.12"
    const val HMAC_SHA1 = "1.2.840.113549.2.7"
    const val HMAC_SHA224 = "1.2.840.113549.2.8"
    const val HMAC_SHA256 = "1.2.840.113549.2.9"
    const val HMAC_SHA384 = "1.2.840.113549.2.10"
    const val HMAC_SHA512 = "1.2.840.113549.2.11"
    const val AES128_CBC = "2.16.840.1.101.3.4.1.2"
    const val AES192_CBC = "2.16.840.1.101.3.4.1.22"
    const val AES256_CBC = "2.16.840.1.101.3.4.1.42"
    const val DES_EDE3_CBC = "1.2.840.113549.3.7"
}

object Certs {
    /** Años que vale un certificado recién creado. Largo a propósito: nadie se acuerda de renovarlo. */
    const val CERT_YEARS = 20

    /** Vueltas de PBKDF2 al proteger con contraseña un certificado exportado (las mismas que en el escritorio). */
    const val EXPORT_ROUNDS = 200_000

    /** Tope de vueltas que se aceptan al leer una clave cifrada: un archivo raro no puede dejar el teléfono pensando. */
    private const val MAX_ROUNDS = 5_000_000

    private const val OLD_CIPHER = "La clave está cifrada con un método que Onda no sabe leer. Conviértela antes con: openssl pkcs8 -topk8 -v2 aes-256-cbc -in clave.pem -out nueva.pem"

    private val random = SecureRandom()

    private fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

    private fun hex(b: ByteArray): String {
        val s = StringBuilder(b.size * 2)
        for (x in b) s.append("0123456789abcdef"[(x.toInt() shr 4) and 15]).append("0123456789abcdef"[x.toInt() and 15])
        return s.toString()
    }

    private fun unhex(s: String): ByteArray {
        require(s.length % 2 == 0 && s.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) { "hex" }
        return ByteArray(s.length / 2) { ((Character.digit(s[it * 2], 16) shl 4) or Character.digit(s[it * 2 + 1], 16)).toByte() }
    }

    internal fun pem(label: String, der: ByteArray): String =
        "-----BEGIN $label-----\n" + Base64.getEncoder().encodeToString(der).chunked(64).joinToString("\n") + "\n-----END $label-----\n"

    // ───────────────────────── crear ─────────────────────────

    /** Crea un certificado nuevo con su clave (ECDSA P-256: pequeña, rápida y admitida en todas partes). */
    fun generateIdentity(name: String = "Onda IRC", now: Long = System.currentTimeMillis()): CertPair {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"), random)
        val pair = gen.generateKeyPair()
        return CertPair(selfSigned(pair.private, pair.public, name, now), pem("PRIVATE KEY", pair.private.encoded))
    }

    /**
     * Certificado autofirmado (ECDSA con SHA-256) para un par de claves. No lleva extensiones: los servidores de
     * IRC solo calculan su huella.
     */
    internal fun selfSigned(key: PrivateKey, public: PublicKey, name: String, now: Long): String {
        val algorithm = Der.seq(Der.oid(Oid.ECDSA_SHA256))
        val serial = ByteArray(16).also { random.nextBytes(it) }
        serial[0] = (serial[0].toInt() and 0x7f).coerceAtLeast(1).toByte()
        // Un día de margen hacia atrás por si el reloj del servidor va retrasado.
        val from = now - 86_400_000L
        val to = Der.utc().also {
            it.timeInMillis = from
            it.add(Calendar.YEAR, CERT_YEARS)
        }.timeInMillis
        val who = Der.seq(Der.set(Der.seq(Der.oid(Oid.COMMON_NAME), Der.utf8(name))))
        val tbs = Der.seq(Der.tlv(0xa0, Der.int(2)), Der.int(BigInteger(1, serial)), algorithm, who, Der.seq(Der.time(from), Der.time(to)), who, public.encoded)
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(key)
        signer.update(tbs)
        return pem("CERTIFICATE", Der.seq(tbs, algorithm, Der.bits(signer.sign())))
    }

    // ───────────────────────── leer ─────────────────────────

    /** Un bloque «-----BEGIN X-----» de un archivo PEM. */
    internal class Block(
        val label: String,
        val der: ByteArray,
        /** Con el cifrado antiguo de OpenSSL («Proc-Type: 4,ENCRYPTED»), lo que dice «DEK-Info»: algoritmo y vector inicial. */
        val dek: String,
    )

    private val PEM = Regex("-----BEGIN ([A-Z0-9 ]+)-----(.*?)-----END \\1-----", RegexOption.DOT_MATCHES_ALL)

    internal fun blocks(text: String): List<Block> = PEM.findAll(text).mapNotNull { m ->
        val data = StringBuilder()
        var dek = ""
        var encrypted = false
        for (raw in m.groupValues[2].lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            // Las cabeceras llevan dos puntos, que en base64 no existen.
            val colon = line.indexOf(':')
            if (colon > 0) {
                val name = line.substring(0, colon).trim().lowercase()
                val value = line.substring(colon + 1).trim()
                if (name == "proc-type" && value.replace(" ", "").equals("4,ENCRYPTED", ignoreCase = true)) encrypted = true
                if (name == "dek-info") dek = value
            } else {
                data.append(line)
            }
        }
        val der = try {
            Base64.getDecoder().decode(data.toString())
        } catch (_: IllegalArgumentException) {
            return@mapNotNull null
        }
        Block(m.groupValues[1], der, if (encrypted) dek.ifEmpty { "?" } else "")
    }.toList()

    private fun parseCert(der: ByteArray): X509Certificate =
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate

    /** Los certificados de un PEM, en su orden. */
    internal fun certificates(pem: String): List<X509Certificate> = blocks(pem).filter { it.label.endsWith("CERTIFICATE") }.map { parseCert(it.der) }

    /**
     * Lee un certificado y su clave de uno o varios archivos PEM (juntos en uno, como los de mIRC o HexChat, o por
     * separado: «.crt» y «.key»). Lo devuelve ya comprobado y con la clave sin cifrar.
     */
    fun importIdentity(texts: List<String>, passphrase: String? = null): CertPair {
        val all = texts.flatMap { blocks(it) }
        val certBlocks = all.filter { it.label == "CERTIFICATE" || it.label == "X509 CERTIFICATE" || it.label == "TRUSTED CERTIFICATE" }
        val keyBlocks = all.filter { it.label.endsWith("PRIVATE KEY") }
        if (certBlocks.isEmpty() && keyBlocks.isEmpty()) {
            throw CertException(CertException.Code.FORMAT, "Ese archivo no es un certificado en formato PEM (los que empiezan por «-----BEGIN CERTIFICATE-----»).")
        }
        if (certBlocks.isEmpty()) throw CertException(CertException.Code.NO_CERT, "Ahí está la clave privada, pero falta el certificado. Elige también su archivo (.crt, .cer o .pem).")
        if (keyBlocks.isEmpty()) throw CertException(CertException.Code.NO_KEY, "Ahí está el certificado, pero falta su clave privada. Elige también su archivo (.key o .pem).")

        // Un bloque ilegible no impide usar los demás.
        val certs = certBlocks.mapNotNull { runCatching { parseCert(it.der) }.getOrNull() }
        if (certs.isEmpty()) throw CertException(CertException.Code.FORMAT, "No se ha podido leer el certificado: el archivo está dañado.")
        val key = readKey(keyBlocks[0], passphrase, certs)
        // El certificado que corresponde a la clave va el primero; el resto (intermedios), detrás y en su orden.
        val own = certs.firstOrNull { matches(key, it.publicKey) } ?: throw CertException(CertException.Code.MISMATCH, "La clave privada no es la de ese certificado.")
        val chain = listOf(own) + certs.filter { it !== own }
        val encoded = key.encoded ?: throw CertException(CertException.Code.FORMAT, "Ese tipo de clave no sirve para conectar.")
        return CertPair(chain.joinToString("") { pem("CERTIFICATE", it.encoded) }, pem("PRIVATE KEY", encoded))
    }

    private fun readKey(block: Block, passphrase: String?, certs: List<X509Certificate>): PrivateKey {
        val encrypted = block.label == "ENCRYPTED PRIVATE KEY" || block.dek.isNotEmpty()
        if (encrypted && passphrase.isNullOrEmpty()) throw CertException(CertException.Code.PROTECTED, "La clave privada está protegida con contraseña.")
        val wrong = CertException(CertException.Code.WRONG_PASSWORD, "Esa no es la contraseña de la clave privada.")
        val broken = CertException(CertException.Code.FORMAT, "No se ha podido leer la clave privada: el archivo está dañado o no es una clave.")
        var label = block.label
        var der = block.der
        try {
            if (block.dek.isNotEmpty()) {
                der = legacyDecrypt(der, block.dek, passphrase!!)
            } else if (label == "ENCRYPTED PRIVATE KEY") {
                der = pbes2Decrypt(der, passphrase!!)
                label = "PRIVATE KEY"
            }
            val pkcs8 = when (label) {
                "PRIVATE KEY" -> der
                // Los formatos propios de cada tipo de clave (los de OpenSSL de siempre) se envuelven en el común.
                "RSA PRIVATE KEY" -> Der.seq(Der.int(0), Der.seq(Der.oid(Oid.RSA), Der.NULL), Der.octets(der))
                "EC PRIVATE KEY" -> Der.seq(Der.int(0), Der.seq(Der.oid(Oid.EC_PUBLIC_KEY), curveOf(der, certs)), Der.octets(der))
                else -> throw CertException(CertException.Code.FORMAT, "Ese tipo de clave no sirve para conectar.")
            }
            val algorithm = when (Der.read(pkcs8).children()[1].children()[0].oid()) {
                Oid.RSA -> "RSA"
                Oid.RSA_PSS -> "RSASSA-PSS"
                Oid.EC_PUBLIC_KEY -> "EC"
                Oid.ED25519 -> "Ed25519"
                else -> throw CertException(CertException.Code.FORMAT, "Ese tipo de clave no sirve para conectar.")
            }
            val factory = try {
                KeyFactory.getInstance(algorithm)
            } catch (_: NoSuchAlgorithmException) {
                throw CertException(CertException.Code.FORMAT, "Este dispositivo no admite claves de tipo $algorithm. Usa un certificado con clave ECDSA o RSA, o crea uno aquí.")
            }
            return factory.generatePrivate(PKCS8EncodedKeySpec(pkcs8))
        } catch (e: CertException) {
            throw e
        } catch (_: GeneralSecurityException) {
            // Con una contraseña que no es, lo descifrado no tiene ni pies ni cabeza.
            throw if (encrypted) wrong else broken
        } catch (_: RuntimeException) {
            throw if (encrypted) wrong else broken
        }
    }

    /** La curva de una clave «EC PRIVATE KEY»: la dice ella misma o, si no, el certificado al que acompaña. */
    private fun curveOf(sec1: ByteArray, certs: List<X509Certificate>): ByteArray {
        Der.read(sec1).children().firstOrNull { it.tag == 0xa0 }?.let { return it.children()[0].encoded }
        for (c in certs) {
            val algorithm = Der.read(c.publicKey.encoded).children()[0].children()
            if (algorithm[0].oid() == Oid.EC_PUBLIC_KEY && algorithm.size > 1) return algorithm[1].encoded
        }
        throw CertException(CertException.Code.FORMAT, "No se ha podido leer la clave privada: no dice de qué curva es.")
    }

    private class CipherSpec(val transformation: String, val keyAlgorithm: String, val keyLength: Int)

    private fun decrypt(spec: CipherSpec, key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(spec.transformation)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, spec.keyAlgorithm), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    /** El cifrado de claves de OpenSSL de toda la vida: «Proc-Type: 4,ENCRYPTED» y «DEK-Info: AES-256-CBC,…». */
    private fun legacyDecrypt(data: ByteArray, dek: String, passphrase: String): ByteArray {
        val spec = when (dek.substringBefore(',').trim().uppercase()) {
            "AES-128-CBC" -> CipherSpec("AES/CBC/PKCS5Padding", "AES", 16)
            "AES-192-CBC" -> CipherSpec("AES/CBC/PKCS5Padding", "AES", 24)
            "AES-256-CBC" -> CipherSpec("AES/CBC/PKCS5Padding", "AES", 32)
            "DES-EDE3-CBC" -> CipherSpec("DESede/CBC/PKCS5Padding", "DESede", 24)
            else -> throw CertException(CertException.Code.FORMAT, OLD_CIPHER)
        }
        val iv = try {
            unhex(dek.substringAfter(',', "").trim())
        } catch (_: IllegalArgumentException) {
            throw CertException(CertException.Code.FORMAT, "No se ha podido leer la clave privada: el archivo está dañado o no es una clave.")
        }
        // La clave sale de la contraseña con MD5 (EVP_BytesToKey, una vuelta); la sal son los 8 primeros bytes del vector.
        val md5 = MessageDigest.getInstance("MD5")
        val pass = passphrase.toByteArray(Charsets.UTF_8)
        var key = ByteArray(0)
        var previous = ByteArray(0)
        while (key.size < spec.keyLength) {
            md5.update(previous)
            md5.update(pass)
            md5.update(iv, 0, 8)
            previous = md5.digest()
            key += previous
        }
        return decrypt(spec, key.copyOf(spec.keyLength), iv, data)
    }

    /** «ENCRYPTED PRIVATE KEY» con PBES2 (PBKDF2 y AES o 3DES): lo que escribe cualquier OpenSSL moderno, y Onda. */
    private fun pbes2Decrypt(der: ByteArray, passphrase: String): ByteArray {
        val top = Der.read(der).children()
        val scheme = top[0].children()
        if (scheme[0].oid() != Oid.PBES2) throw CertException(CertException.Code.FORMAT, OLD_CIPHER)
        val (kdf, encryption) = scheme[1].children().let { it[0].children() to it[1].children() }
        if (kdf[0].oid() != Oid.PBKDF2) throw CertException(CertException.Code.FORMAT, OLD_CIPHER)
        val params = kdf[1].children()
        val salt = params[0].content
        val rounds = params[1].int()
        if (rounds.signum() <= 0 || rounds.bitLength() > 31 || rounds.toInt() > MAX_ROUNDS) throw CertException(CertException.Code.FORMAT, OLD_CIPHER)
        // Si no dice con qué función, es HMAC-SHA1.
        var prf = "HmacSHA1"
        for (extra in params.drop(2)) {
            if (extra.tag != 0x30) continue
            prf = when (extra.children()[0].oid()) {
                Oid.HMAC_SHA1 -> "HmacSHA1"
                Oid.HMAC_SHA224 -> "HmacSHA224"
                Oid.HMAC_SHA256 -> "HmacSHA256"
                Oid.HMAC_SHA384 -> "HmacSHA384"
                Oid.HMAC_SHA512 -> "HmacSHA512"
                else -> throw CertException(CertException.Code.FORMAT, OLD_CIPHER)
            }
        }
        val spec = when (encryption[0].oid()) {
            Oid.AES128_CBC -> CipherSpec("AES/CBC/PKCS5Padding", "AES", 16)
            Oid.AES192_CBC -> CipherSpec("AES/CBC/PKCS5Padding", "AES", 24)
            Oid.AES256_CBC -> CipherSpec("AES/CBC/PKCS5Padding", "AES", 32)
            Oid.DES_EDE3_CBC -> CipherSpec("DESede/CBC/PKCS5Padding", "DESede", 24)
            else -> throw CertException(CertException.Code.FORMAT, OLD_CIPHER)
        }
        val key = pbkdf2(prf, passphrase.toByteArray(Charsets.UTF_8), salt, rounds.toInt(), spec.keyLength)
        return decrypt(spec, key, encryption[1].content, top[1].content)
    }

    /** PBKDF2 (RFC 8018) con la función HMAC que se diga. La contraseña va en UTF-8, como la escribe OpenSSL. */
    internal fun pbkdf2(prf: String, password: ByteArray, salt: ByteArray, rounds: Int, length: Int): ByteArray {
        val mac = Mac.getInstance(prf)
        mac.init(SecretKeySpec(password, prf))
        val out = ByteArray(length)
        var block = 1
        var at = 0
        while (at < length) {
            mac.update(salt)
            mac.update(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
            var u = mac.doFinal()
            val t = u.copyOf()
            for (i in 1 until rounds) {
                u = mac.doFinal(u)
                for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
            }
            val n = minOf(t.size, length - at)
            System.arraycopy(t, 0, out, at, n)
            at += n
            block++
        }
        return out
    }

    /** ¿Es esa la clave del certificado? Se firma algo con ella y se comprueba con la clave pública de él. */
    private fun matches(key: PrivateKey, public: PublicKey): Boolean = try {
        val algorithm = when (key.algorithm.uppercase()) {
            "EC", "ECDSA" -> "SHA256withECDSA"
            "RSA" -> "SHA256withRSA"
            "ED25519", "EDDSA" -> "Ed25519"
            else -> null
        }
        if (algorithm == null) {
            false
        } else {
            val probe = ByteArray(32).also { random.nextBytes(it) }
            val signer = Signature.getInstance(algorithm)
            signer.initSign(key)
            signer.update(probe)
            val signature = signer.sign()
            val verifier = Signature.getInstance(algorithm)
            verifier.initVerify(public)
            verifier.update(probe)
            verifier.verify(signature)
        }
    } catch (_: Exception) {
        false
    }

    // ───────────────────────── enseñar ─────────────────────────

    private fun keyLabel(public: PublicKey): String = when {
        public is ECKey -> when (val bits = public.params.order.bitLength()) {
            256 -> "ECDSA P-256"
            384 -> "ECDSA P-384"
            521 -> "ECDSA P-521"
            else -> "ECDSA $bits"
        }
        public is RSAKey -> "RSA ${public.modulus.bitLength()}"
        public.algorithm.equals("EdDSA", ignoreCase = true) || public.algorithm.equals("Ed25519", ignoreCase = true) -> "Ed25519"
        else -> public.algorithm
    }

    /** El nombre (CN) que lleva dentro el certificado. */
    private fun commonName(x: X509Certificate): String {
        try {
            for (rdn in Der.read(x.subjectX500Principal.encoded).children()) {
                for (pair in rdn.children()) {
                    val (type, value) = pair.children()
                    if (type.oid() != Oid.COMMON_NAME) continue
                    return String(value.content, if (value.tag == 0x1e) Charsets.UTF_16BE else if (value.tag == 0x0c) Charsets.UTF_8 else Charsets.ISO_8859_1)
                }
            }
        } catch (_: RuntimeException) {
        }
        return x.subjectX500Principal.name
    }

    /** Huella, nombre, caducidad y tipo de clave del certificado (el primero, si el PEM trae varios). */
    fun details(certPem: String): CertDetails {
        val x = try {
            certificates(certPem).firstOrNull()
        } catch (_: Exception) {
            null
        } ?: throw CertException(CertException.Code.FORMAT, "No se ha podido leer el certificado: el archivo está dañado.")
        return CertDetails(
            fingerprint = hex(sha256(x.encoded)),
            spki = Base64.getEncoder().encodeToString(sha256(x.publicKey.encoded)),
            subject = commonName(x),
            expires = x.notAfter.time,
            keyType = keyLabel(x.publicKey),
        )
    }

    /** Deja una huella escrita a mano (con dos puntos, espacios o mayúsculas) como la escribe Onda. */
    fun cleanFingerprint(fp: String): String = fp.filter { it.isDigit() || it.lowercaseChar() in 'a'..'f' }.lowercase()

    /** El certificado y su clave listos para presentarlos en una conexión cifrada. */
    fun client(id: CertPair): ClientIdentity {
        val chain = certificates(id.cert)
        val block = blocks(id.key).firstOrNull { it.label == "PRIVATE KEY" } ?: throw CertException(CertException.Code.NO_KEY, "Falta la clave privada del certificado.")
        return ClientIdentity(chain, readKey(block, null, chain))
    }

    // ───────────────────────── escribir ─────────────────────────

    /**
     * El certificado y su clave en un solo PEM, para llevarlo a otro dispositivo o a otro programa. Con contraseña,
     * la clave va cifrada (PKCS#8 con PBES2: PBKDF2-HMAC-SHA256 y AES-256-CBC, que es lo que entiende cualquier
     * OpenSSL moderno); sin ella, en claro, y quien tenga el archivo puede hacerse pasar por ti.
     */
    fun exportIdentity(id: CertPair, passphrase: String? = null): String {
        var keyPem = id.key.trimEnd() + "\n"
        if (!passphrase.isNullOrEmpty()) {
            val plain = blocks(id.key).first { it.label == "PRIVATE KEY" }.der
            val salt = ByteArray(16).also { random.nextBytes(it) }
            val iv = ByteArray(16).also { random.nextBytes(it) }
            val derived = pbkdf2("HmacSHA256", passphrase.toByteArray(Charsets.UTF_8), salt, EXPORT_ROUNDS, 32)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(derived, "AES"), IvParameterSpec(iv))
            val kdf = Der.seq(Der.oid(Oid.PBKDF2), Der.seq(Der.octets(salt), Der.int(EXPORT_ROUNDS.toLong()), Der.seq(Der.oid(Oid.HMAC_SHA256), Der.NULL)))
            val scheme = Der.seq(Der.oid(Oid.AES256_CBC), Der.octets(iv))
            keyPem = pem("ENCRYPTED PRIVATE KEY", Der.seq(Der.seq(Der.oid(Oid.PBES2), Der.seq(kdf, scheme)), Der.octets(cipher.doFinal(plain))))
        }
        return id.cert.trimEnd() + "\n" + keyPem
    }
}
