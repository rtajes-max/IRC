package es.rogertp.onda.core

import es.rogertp.onda.core.model.Catalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogTest {
    @Test
    fun `las redes que se ensenan al estrenar la app`() {
        val featured = Catalog.featured()
        assertEquals(5, featured.size)
        // La de casa primero; después las de habla hispana, de más a menos gente; y para completar, la mayor del resto.
        assertSame(Catalog.ROGERNET, featured.first())
        val spanish = Catalog.networks.filter { it !== Catalog.ROGERNET && it.category.isEmpty() && it.lang.startsWith("Español") }
        assertTrue(spanish.isNotEmpty())
        assertEquals(spanish.take(4), featured.subList(1, 1 + minOf(4, spanish.size)))
        assertEquals(spanish.sortedByDescending { it.users }, spanish)
        // Ninguna de las dedicadas a adultos o descargas, ninguna repetida, y todas están en el catálogo completo.
        assertTrue(featured.all { it.category.isEmpty() })
        assertEquals(featured.size, featured.map { it.host.lowercase() }.toSet().size)
        assertTrue(Catalog.networks.containsAll(featured))
        assertEquals(listOf(Catalog.ROGERNET), Catalog.featured(1))
    }

    @Test
    fun `buscar una red por su servidor`() {
        assertSame(Catalog.ROGERNET, Catalog.byHost("IRC.RogerTP.es"))
        val other = Catalog.networks[1]
        assertSame(other, Catalog.byHost(other.host))
        assertEquals(null, Catalog.byHost("no.existe.example"))
    }
}
