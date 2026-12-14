package es.rogertp.onda.core.cert

import es.rogertp.onda.core.engine.MemoryStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** Un cifrado de mentira (le da la vuelta al texto): basta para ver qué se guarda cifrado y qué pasa cuando no se puede abrir. */
class FakeBox(var broken: Boolean = false) : SecretBox {
    var sealed = 0
    var opened = 0

    override fun seal(plain: String): String? {
        if (broken) return null
        sealed++
        return Base64.getEncoder().encodeToString(plain.reversed().toByteArray())
    }

    override fun open(sealed: String): String? {
        if (broken) return null
        opened++
        return runCatching { String(Base64.getDecoder().decode(sealed)).reversed() }.getOrNull()
    }
}

class CertStoreTest {
    private val storage = MemoryStorage()

    private fun saved(): String = storage.files[CertStore.FILE] ?: ""

    @Test
    fun `lo creado queda guardado y se puede usar al volver a abrir`() {
        val store = CertStore(storage, clock = { 1_700_000_000_000 })
        assertTrue(store.certs.value.isEmpty())
        val info = store.create("  El de\n casa  ")
        assertEquals("El de casa", info.name)
        assertEquals("ECDSA P-256", info.keyType)
        assertEquals(1_700_000_000_000, info.created)
        assertFalse(info.locked)
        assertEquals(listOf(info), store.certs.value)
        assertNotNull(store.identity(info.fp))
        assertNull(store.identity(""))
        assertNull(store.identity("0".repeat(64)))

        val again = CertStore(storage)
        again.load()
        assertEquals(listOf(info), again.certs.value)
        assertEquals(store.identity(info.fp)!!.key, again.identity(info.fp)!!.key)
        assertEquals(info, again.info(info.fp))
    }

    @Test
    fun `sin nombre, lleva el que tiene dentro el certificado`() {
        val store = CertStore(storage)
        assertEquals("Onda IRC", store.create("").name)
        assertEquals("x".repeat(60), store.create("x".repeat(200)).name)
    }

    @Test
    fun `la clave se guarda cifrada cuando hay con que`() {
        val box = FakeBox()
        val store = CertStore(storage, box)
        val info = store.create("Operador")
        assertTrue(saved().contains(Secrets.PREFIX))
        assertFalse("La clave no puede quedar legible en disco", saved().contains("PRIVATE KEY"))
        // El certificado no es secreto: va tal cual.
        assertTrue(saved().contains("BEGIN CERTIFICATE"))

        val again = CertStore(storage, box)
        assertEquals(store.identity(info.fp)!!.key, again.identity(info.fp)!!.key)
        assertFalse(again.certs.value.single().locked)
    }

    @Test
    fun `sin con que cifrar se guarda tal cual, y luego se sigue leyendo`() {
        val info = CertStore(storage, FakeBox(broken = true)).create("Sin cifrar")
        assertTrue(saved().contains("PRIVATE KEY"))
        // Más adelante el dispositivo ya puede cifrar: lo que estaba en claro se sigue entendiendo.
        val later = CertStore(storage, FakeBox())
        assertNotNull(later.identity(info.fp))
        later.create("Otro")
        assertFalse(saved().contains("PRIVATE KEY"))
    }

    @Test
    fun `una clave que no se puede abrir no se pierde ni se usa`() {
        val box = FakeBox()
        val store = CertStore(storage, box)
        val info = store.create("Operador")
        val key = store.identity(info.fp)!!.key
        val sealedBefore = saved()

        // Otro día el almacén de claves del dispositivo no responde.
        val bad = CertStore(storage, FakeBox(broken = true))
        bad.load()
        val shown = bad.certs.value.single()
        assertTrue(shown.locked)
        assertEquals(info.fp, shown.fp)
        assertEquals("Operador", shown.name)
        assertNull(bad.identity(info.fp))
        assertEquals(CertException.Code.NO_KEY, runCatching { bad.export(info.fp) }.exceptionOrNull().let { (it as CertException).code })
        // Guardar otra cosa mientras tanto conserva lo que había de aquel.
        val other = bad.create("Nuevo")
        assertTrue(saved().contains(sealedBefore.substringAfter(Secrets.PREFIX).substringBefore('"')))

        // Y cuando vuelve a responder, ahí sigue.
        val good = CertStore(storage, box)
        assertEquals(key, good.identity(info.fp)!!.key)
        assertEquals(setOf(info.fp, other.fp), good.certs.value.map { it.fp }.toSet())
        assertFalse(good.certs.value.first { it.fp == info.fp }.locked)
    }

    @Test
    fun `importar lo mismo dos veces no lo duplica, y devuelve la clave a uno que no se abria`() {
        val pem = Certs.exportIdentity(Certs.generateIdentity())
        val box = FakeBox()
        val store = CertStore(storage, box, clock = { 5 })
        val first = store.import(listOf(pem), "Importado")
        val second = store.import(listOf(pem), "Otro nombre")
        assertEquals(first, second)
        assertEquals(1, store.certs.value.size)

        val bad = CertStore(storage, FakeBox(broken = true), clock = { 9 })
        assertTrue(bad.info(first.fp)!!.locked)
        val fixed = bad.import(listOf(pem), "")
        assertFalse(fixed.locked)
        assertEquals("Importado", fixed.name)
        assertEquals(5L, fixed.created)
        assertNotNull(bad.identity(first.fp))
    }

    @Test
    fun `importar avisa de lo que falla sin guardar nada`() {
        val store = CertStore(storage)
        val locked = Certs.exportIdentity(Certs.generateIdentity(), "secreto")
        assertEquals(CertException.Code.PROTECTED, (runCatching { store.import(listOf(locked), "x") }.exceptionOrNull() as CertException).code)
        assertEquals(CertException.Code.WRONG_PASSWORD, (runCatching { store.import(listOf(locked), "x", "otra") }.exceptionOrNull() as CertException).code)
        assertTrue(store.certs.value.isEmpty())
        assertEquals("", saved())
        assertEquals("x", store.import(listOf(locked), "x", "secreto").name)
    }

    @Test
    fun `exporta para llevarlo a otro dispositivo`() {
        val store = CertStore(storage, FakeBox())
        val info = store.create("Portátil")
        val open = store.export(info.fp)
        assertTrue(open.contains("BEGIN PRIVATE KEY"))
        val locked = store.export(info.fp, "secreto")
        assertFalse(locked.contains("BEGIN PRIVATE KEY"))

        val elsewhere = CertStore(MemoryStorage())
        assertEquals(info.fp, elsewhere.import(listOf(locked), "Traído", "secreto").fp)
        assertEquals(info.spki, elsewhere.certs.value.single().spki)
    }

    @Test
    fun `borrar lo quita del disco`() {
        val store = CertStore(storage)
        val a = store.create("A")
        val b = store.create("B")
        assertTrue(store.remove(a.fp))
        assertFalse(store.remove(a.fp))
        assertEquals(listOf(b), store.certs.value)
        assertNull(store.identity(a.fp))
        assertFalse(saved().contains(a.fp))
        assertEquals(listOf(b), CertStore(storage).also { it.load() }.certs.value)
    }

    @Test
    fun `un archivo estropeado no impide empezar de nuevo`() {
        storage.files[CertStore.FILE] = "{esto no es json"
        val store = CertStore(storage)
        store.load()
        assertTrue(store.certs.value.isEmpty())
        assertEquals(1, CertStore(storage).also { it.create("Nuevo") }.certs.value.size)

        // Una entrada con el certificado ilegible se salta; las demás valen.
        val good = store.create("Bueno")
        storage.files[CertStore.FILE] = saved().replace("\"certs\":[", "\"certs\":[{\"fp\":\"x\",\"cert\":\"roto\",\"key\":\"roto\"},")
        assertEquals(listOf(good.fp), CertStore(storage).also { it.load() }.certs.value.map { it.fp })
    }
}
