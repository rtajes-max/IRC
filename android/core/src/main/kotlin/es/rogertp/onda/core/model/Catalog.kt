package es.rogertp.onda.core.model

import es.rogertp.onda.core.irc.Irc
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Una red pública del catálogo (copia reducida del catálogo del escritorio: ver test/android-catalog.test.ts). */
@Serializable
data class CatalogNetwork(
    val name: String,
    val lang: String = "",
    val users: Int = 0,
    /** «adultos» o «descargas» en las redes dedicadas a eso; vacío en el resto. */
    val category: String = "",
    val host: String,
    val port: Int = 6697,
    val tls: Boolean = true,
)

object Catalog {
    /** La red de casa: es la que se propone al estrenar la app. */
    val ROGERNET = CatalogNetwork(name = "RogerNet", lang = "Español · la red de Onda", host = "irc.rogertp.es", port = 6697, tls = true)

    /** Canales en los que se entra al estrenar una red. */
    private val FIRST_CHANNELS = mapOf("irc.rogertp.es" to listOf("#general"))

    private val json = Json { ignoreUnknownKeys = true }

    val networks: List<CatalogNetwork> by lazy {
        val text = Catalog::class.java.getResourceAsStream("/onda/redes.json")?.use { it.readBytes().toString(Charsets.UTF_8) }
        val rest = if (text == null) emptyList() else json.decodeFromString<List<CatalogNetwork>>(text)
        listOf(ROGERNET) + rest.filter { !it.host.equals(ROGERNET.host, ignoreCase = true) }
    }

    fun search(query: String): List<CatalogNetwork> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return networks
        return networks.filter { it.name.lowercase().contains(q) || it.lang.lowercase().contains(q) || it.host.lowercase().contains(q) }
    }

    /** Identificador estable a partir de un nombre: «Libera.Chat» → «libera-chat». */
    fun slug(name: String): String {
        val s = StringBuilder()
        for (c in name.lowercase()) {
            when {
                c in 'a'..'z' || c in '0'..'9' -> s.append(c)
                s.isNotEmpty() && s.last() != '-' -> s.append('-')
            }
        }
        return s.toString().trim('-').ifEmpty { "red" }
    }

    /** Un identificador que no esté ya en [taken]. */
    fun freeId(name: String, taken: Collection<String>): String {
        val base = slug(name)
        if (base !in taken) return base
        var n = 2
        while ("$base-$n" in taken) n++
        return "$base-$n"
    }

    fun config(net: CatalogNetwork, taken: Collection<String> = emptyList()): NetworkConfig = NetworkConfig(
        id = freeId(net.name, taken),
        name = net.name,
        host = net.host,
        port = net.port,
        tls = net.tls,
        autojoin = FIRST_CHANNELS[net.host.lowercase()] ?: emptyList(),
    )
}

/** Reglas de los apodos. */
object Nicks {
    const val MAX = 30
    private const val FORBIDDEN = " ,*?!@.:\u0007\t\r\n"

    /** Deja lo escrito en algo que un servidor acepte: sin espacios ni símbolos reservados. */
    fun clean(input: String): String {
        val s = StringBuilder()
        for (c in input) {
            if (c == ' ' && s.isNotEmpty() && s.last() != '_') s.append('_')
            else if (c !in FORBIDDEN && !c.isISOControl()) s.append(c)
            if (s.length >= MAX) break
        }
        while (s.isNotEmpty() && (s[0] == '#' || s[0] == '&' || s[0] == '-' || s[0] == '+' || s[0] == '~' || s[0] == '%' || s[0] == '$')) s.deleteCharAt(0)
        if (s.isNotEmpty() && s[0].isDigit()) s.insert(0, '_')
        return s.toString().take(MAX)
    }

    fun valid(nick: String): Boolean = nick.isNotEmpty() && nick == clean(nick)

    fun same(a: String, b: String): Boolean = Irc.lower(a) == Irc.lower(b)
}
