package es.rogertp.onda.core.cert

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone

/**
 * Los certificados de cliente: crearlos, leer los que traen otros programas y volver a escribirlos.
 *
 * Los archivos de `src/test/resources/certs` son claves de prueba hechas con OpenSSL (y una exportada con Onda
 * para escritorio): véase su LEEME. Las huellas esperadas son las que da el propio OpenSSL.
 */
class CertsTest {
    private fun file(name: String): String = CertsTest::class.java.getResource("/certs/$name")!!.readText()

    private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    private fun code(block: () -> Unit): CertException.Code = try {
        block()
        fail("Tenía que fallar")
        throw IllegalStateException()
    } catch (e: CertException) {
        assertTrue("El aviso tiene que decir algo: «${e.message}»", !e.message.isNullOrBlank())
        e.code
    }

    /** Lo importado sirve para conectar: es la clave de ese certificado y está sin cifrar, en el formato común. */
    private fun usable(id: CertPair) {
        assertTrue(id.key.startsWith("-----BEGIN PRIVATE KEY-----\n"))
        val client = Certs.client(id)
        val algorithm = when (client.key.algorithm.uppercase()) {
            "EC" -> "SHA256withECDSA"
            "RSA" -> "SHA256withRSA"
            else -> "Ed25519"
        }
        val data = "onda".toByteArray()
        val signature = Signature.getInstance(algorithm).run {
            initSign(client.key)
            update(data)
            sign()
        }
        val ok = Signature.getInstance(algorithm).run {
            initVerify(client.chain[0].publicKey)
            update(data)
            verify(signature)
        }
        assertTrue(ok)
    }

    @Test
    fun `crea un certificado autofirmado que cualquiera sabe leer`() {
        val now = System.currentTimeMillis()
        val id = Certs.generateIdentity(now = now)
        val d = Certs.details(id.cert)
        assertTrue(d.fingerprint, Regex("[0-9a-f]{64}").matches(d.fingerprint))
        assertTrue(d.spki, Regex("[A-Za-z0-9+/]{43}=").matches(d.spki))
        assertEquals("Onda IRC", d.subject)
        assertEquals("ECDSA P-256", d.keyType)
        // Vale veinte años (y empieza un día antes, por si el reloj del servidor va retrasado).
        val end = GregorianCalendar(TimeZone.getTimeZone("UTC")).also {
            it.timeInMillis = now - 86_400_000L
            it.add(Calendar.YEAR, Certs.CERT_YEARS)
        }.timeInMillis
        assertEquals((end / 1000) * 1000, d.expires)

        val x = Certs.certificates(id.cert).single()
        assertEquals(3, x.version)
        assertEquals("SHA256withECDSA", x.sigAlgName)
        assertEquals(x.subjectX500Principal, x.issuerX500Principal)
        assertTrue(x.serialNumber.signum() > 0)
        x.verify(x.publicKey)
        x.checkValidity()
        usable(id)

        // Cada uno es distinto.
        assertFalse(d.fingerprint == Certs.details(Certs.generateIdentity().cert).fingerprint)
    }

    @Test
    fun `las fechas a partir de 2050 van en el formato largo`() {
        val in2040 = GregorianCalendar(TimeZone.getTimeZone("UTC")).also { it.set(2040, Calendar.MARCH, 5, 12, 0, 0) }.timeInMillis
        val id = Certs.generateIdentity(name = "Año 2060", now = in2040)
        val x = Certs.certificates(id.cert).single()
        val end = GregorianCalendar(TimeZone.getTimeZone("UTC")).also { it.time = x.notAfter }
        assertEquals(2060, end.get(Calendar.YEAR))
        assertEquals(Calendar.MARCH, end.get(Calendar.MONTH))
        assertEquals(4, end.get(Calendar.DAY_OF_MONTH))
        assertEquals("Año 2060", Certs.details(id.cert).subject)
        x.verify(x.publicKey)
    }

    @Test
    fun `lee las claves sin cifrar de OpenSSL, con su huella de siempre`() {
        val ec = Certs.importIdentity(listOf(file("ec-sec1.pem")))
        val d = Certs.details(ec.cert)
        assertEquals(EC_FP, d.fingerprint)
        assertEquals(EC_SPKI, d.spki)
        assertEquals("Prueba EC", d.subject)
        assertEquals("ECDSA P-256", d.keyType)
        assertEquals(EC_END * 1000, d.expires)
        usable(ec)

        val rsa = Certs.importIdentity(listOf(file("rsa-pkcs1.pem")))
        val r = Certs.details(rsa.cert)
        assertEquals(RSA_FP, r.fingerprint)
        assertEquals(RSA_SPKI, r.spki)
        assertEquals("Prueba RSA", r.subject)
        assertEquals("RSA 2048", r.keyType)
        usable(rsa)
    }

    @Test
    fun `lee claves Ed25519 donde el sistema las admite`() {
        assumeTrue(runCatching { KeyFactory.getInstance("Ed25519") }.isSuccess)
        val id = Certs.importIdentity(listOf(file("ed25519.pem")))
        val d = Certs.details(id.cert)
        assertEquals(ED_FP, d.fingerprint)
        assertEquals(ED_SPKI, d.spki)
        assertEquals("Ed25519", d.keyType)
        usable(id)
    }

    @Test
    fun `el certificado y la clave pueden venir en archivos distintos y en cualquier orden`() {
        val id = Certs.importIdentity(listOf(file("ec-cifrada.key"), file("ec.crt")), "secreto")
        assertEquals(EC_FP, Certs.details(id.cert).fingerprint)
        usable(id)
    }

    @Test
    fun `lee las claves protegidas con contrasena, modernas y antiguas`() {
        // PKCS#8 con PBKDF2-SHA1 y 3DES; el cifrado antiguo de OpenSSL con AES y con 3DES.
        for ((name, fp) in listOf("ec-3des.pem" to EC_FP, "rsa-antigua.pem" to RSA_FP, "ec-antigua.pem" to EC_FP)) {
            val id = Certs.importIdentity(listOf(file(name)), "secreto")
            assertEquals(name, fp, Certs.details(id.cert).fingerprint)
            usable(id)
        }
    }

    @Test
    fun `lee lo que exporta Onda para escritorio`() {
        val id = Certs.importIdentity(listOf(file("escritorio.pem")), "contraseña ñ 1")
        assertEquals(EC_FP, Certs.details(id.cert).fingerprint)
        usable(id)
        // Es la misma clave que la del archivo original (cada programa la envuelve a su manera; el número es el mismo).
        val original = Certs.client(Certs.importIdentity(listOf(file("ec-sec1.pem")))).key as ECPrivateKey
        assertEquals(original.s, (Certs.client(id).key as ECPrivateKey).s)
    }

    @Test
    fun `dice que hace falta contrasena, y cuando no es esa`() {
        val protected = listOf(listOf(file("ec-cifrada.key"), file("ec.crt")), listOf(file("ec-3des.pem")), listOf(file("rsa-antigua.pem")), listOf(file("ec-antigua.pem")), listOf(file("escritorio.pem")))
        for (texts in protected) {
            assertEquals(CertException.Code.PROTECTED, code { Certs.importIdentity(texts) })
            assertEquals(CertException.Code.PROTECTED, code { Certs.importIdentity(texts, "") })
            assertEquals(CertException.Code.WRONG_PASSWORD, code { Certs.importIdentity(texts, "otra") })
        }
    }

    @Test
    fun `explica que falta en lo que se le da`() {
        val key = "-----BEGIN EC PRIVATE KEY-----" + file("ec-sec1.pem").substringAfter("-----BEGIN EC PRIVATE KEY-----")
        assertEquals(CertException.Code.NO_KEY, code { Certs.importIdentity(listOf(file("ec.crt"))) })
        assertEquals(CertException.Code.NO_CERT, code { Certs.importIdentity(listOf(key)) })
        assertEquals(CertException.Code.FORMAT, code { Certs.importIdentity(listOf("hola, esto no es un certificado")) })
        assertEquals(CertException.Code.FORMAT, code { Certs.importIdentity(emptyList()) })
        // Un .p12 (binario) leído como texto.
        assertEquals(CertException.Code.FORMAT, code { Certs.importIdentity(listOf("0\u0082\u0009\u0001\u0002\u0001\u00030\u0082")) })
        // La clave de otro certificado.
        val rsaCert = file("rsa-pkcs1.pem").substringBefore("-----BEGIN RSA PRIVATE KEY-----")
        assertEquals(CertException.Code.MISMATCH, code { Certs.importIdentity(listOf(rsaCert, key)) })
        // Un certificado o una clave con el contenido estropeado.
        assertEquals(CertException.Code.FORMAT, code { Certs.importIdentity(listOf("-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----\n", key)) })
        assertEquals(CertException.Code.FORMAT, code { Certs.importIdentity(listOf(file("ec.crt"), "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----\n")) })
        assertEquals(CertException.Code.FORMAT, code { Certs.details("nada") })
    }

    @Test
    fun `con varios certificados, el de la clave va el primero`() {
        val other = file("rsa-pkcs1.pem").substringBefore("-----BEGIN RSA PRIVATE KEY-----")
        val id = Certs.importIdentity(listOf(other + file("ec-sec1.pem")))
        assertEquals(EC_FP, Certs.details(id.cert).fingerprint)
        val chain = Certs.client(id).chain
        assertEquals(2, chain.size)
        assertEquals("CN=Prueba RSA", chain[1].subjectX500Principal.name)
    }

    @Test
    fun `lo que exporta se vuelve a leer, con contrasena y sin ella`() {
        val id = Certs.generateIdentity()
        val fp = Certs.details(id.cert).fingerprint

        val open = Certs.exportIdentity(id)
        assertTrue(open.contains("-----BEGIN CERTIFICATE-----") && open.contains("-----BEGIN PRIVATE KEY-----"))
        val back = Certs.importIdentity(listOf(open))
        assertEquals(fp, Certs.details(back.cert).fingerprint)
        assertEquals(id.key, back.key)
        assertEquals(id.cert, back.cert)

        val locked = Certs.exportIdentity(id, "clave larga con eñe y 🌊")
        assertTrue(locked.contains("-----BEGIN ENCRYPTED PRIVATE KEY-----"))
        assertFalse(locked.contains("-----BEGIN PRIVATE KEY-----"))
        assertEquals(CertException.Code.PROTECTED, code { Certs.importIdentity(listOf(locked)) })
        assertEquals(CertException.Code.WRONG_PASSWORD, code { Certs.importIdentity(listOf(locked), "clave larga con ene y 🌊") })
        val again = Certs.importIdentity(listOf(locked), "clave larga con eñe y 🌊")
        assertEquals(id.key, again.key)
        assertEquals(id.cert, again.cert)
        // Cada exportación lleva su propia sal: dos archivos de lo mismo no son iguales.
        assertFalse(locked == Certs.exportIdentity(id, "clave larga con eñe y 🌊"))
    }

    @Test
    fun `PBKDF2 da los valores de referencia`() {
        fun derive(prf: String, password: String, salt: String, rounds: Int, length: Int) = hex(Certs.pbkdf2(prf, password.toByteArray(), salt.toByteArray(), rounds, length))
        assertEquals("ea6c014dc72d6f8ccd1ed92ace1d41f0d8de8957", derive("HmacSHA1", "password", "salt", 2, 20))
        // Más largo que un bloque: se encadenan varios.
        assertEquals("3d2eec4fe41c849b80c8d83662c0e44a8b291a964cf2f07038", derive("HmacSHA1", "passwordPASSWORDpassword", "saltSALTsaltSALTsaltSALTsaltSALTsalt", 4096, 25))
        assertEquals("ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43", derive("HmacSHA256", "password", "salt", 2, 32))
        assertEquals(
            "348c89dbcbd32b2f32d814b8116e84cf2b17347ebc1800181c4e2a1fb8dd53e1c635518c7dac47e9",
            derive("HmacSHA256", "passwordPASSWORDpassword", "saltSALTsaltSALTsaltSALTsaltSALTsalt", 4096, 40),
        )
    }

    @Test
    fun `deja las huellas escritas a mano como las escribe Onda`() {
        assertEquals(EC_FP, Certs.cleanFingerprint(EC_FP.uppercase().chunked(2).joinToString(":")))
        assertEquals("ab12", Certs.cleanFingerprint(" AB 12\n"))
        assertEquals("", Certs.cleanFingerprint("zz"))
    }

    @Test
    fun `DER - lo que escribe lo vuelve a leer`() {
        val oid = "1.2.840.113549.1.5.13"
        val node = Der.read(Der.seq(Der.oid(oid), Der.int(200_000), Der.octets(ByteArray(300) { it.toByte() }), Der.utf8("ñ")))
        val parts = node.children()
        assertEquals(0x30, node.tag)
        assertEquals(oid, parts[0].oid())
        assertEquals(200_000, parts[1].int().toInt())
        assertArrayEquals(ByteArray(300) { it.toByte() }, parts[2].content)
        assertEquals("ñ", String(parts[3].content, Charsets.UTF_8))
        // Un elemento que dice ser más largo que lo que hay no se lee.
        assertTrue(runCatching { Der.read(byteArrayOf(0x30, 0x05, 0x01)) }.isFailure)
        assertTrue(runCatching { Der.read(byteArrayOf(0x30)) }.isFailure)
    }

    @Test
    fun `nada de lo que se imprime lleva la clave`() {
        val id = Certs.generateIdentity()
        assertFalse(id.toString().contains("PRIVATE"))
        assertFalse(Certs.client(id).toString().contains("PRIVATE"))
        assertEquals("ClientIdentity(…)", Certs.client(id).toString())
    }

    private companion object {
        const val EC_FP = "5ebdb718cf7448a7895ea5b8649dc78d79aada4ffd65f4dcf433bd6c35943b94"
        const val EC_SPKI = "SFtcI3R56/pu4H72e9fL4geCzaIiSEEhQsT6lgJQ+lE="
        const val EC_END = 2112594785L
        const val RSA_FP = "eeacbd85f86a44a16a09fbf5d2b23a956cd946c966d7556d24ceeb8cf44eac62"
        const val RSA_SPKI = "ZcZeYHY6l5ZET/VNmZU7QlwTstTl5k+NLQS0VWg56fI="
        const val ED_FP = "4e66ead12f961b242b42d256940ed36f183285ae845c17690de2687d22ec37d0"
        const val ED_SPKI = "OWEX8tV/8TNGoln+JBgOCuRQFcpanWzywOj/oA3rLB4="
    }
}
