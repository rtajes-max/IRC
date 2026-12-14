package es.rogertp.onda.core.engine

import es.rogertp.onda.core.model.BufferId
import es.rogertp.onda.core.model.BufferKind
import es.rogertp.onda.core.model.BufferState
import es.rogertp.onda.core.model.ConnState
import es.rogertp.onda.core.model.LineKind
import es.rogertp.onda.core.model.NetworkConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * El motor contra un servidor IRC de verdad, en Internet: el de RogerNet, que usa UnrealIRCd. No se ejecuta en la
 * comprobación automática de cada cambio: solo si la variable ONDA_REAL dice cuál, p. ej.
 * ONDA_REAL=irc.rogertp.es:6697 (siempre cifrado y con el certificado del servidor verificado; para ensayarla
 * con un servidor montado en local, ONDA_REAL_SIN_VERIFICAR=1 acepta el suyo).
 *
 * Es un servidor con gente dentro: entran dos personas de prueba en un canal de usar y tirar, no se registran
 * cuentas ni se pide el estado de operador, y solo se abren tres conexiones, la tercera pasado un minuto de la
 * primera (UnrealIRCd admite tres por minuto desde un mismo sitio).
 */
class RealTest {
    private val real = System.getenv("ONDA_REAL")
    private val engines = ArrayList<ChatEngine>()
    private val errors = CopyOnWriteArrayList<Throwable>()
    private val tag = (System.currentTimeMillis() % 100000).toString()
    private val channel = "#onda-prueba-$tag"

    /** El servidor de verdad atiende una orden por segundo a quien manda muchas seguidas: se espera con calma. */
    private val calm = 25_000L

    private fun net(): NetworkConfig {
        val (host, port) = real!!.split(':')
        return NetworkConfig(id = "real", name = "Real", host = host, port = port.toInt(), tls = true, allowInvalidCert = System.getenv("ONDA_REAL_SIN_VERIFICAR") != null)
    }

    private fun engine(): ChatEngine =
        ChatEngine(MemoryStorage(), retryDelays = longArrayOf(300, 600)).also {
            it.onError = { e -> errors.add(e) }
            engines.add(it)
        }

    @After
    fun close() {
        for (e in engines) e.shutdown()
        Thread.sleep(500)
        assertTrue("Fallos internos: $errors", errors.isEmpty())
    }

    private suspend fun <T> StateFlow<T>.await(timeoutMs: Long = calm, test: (T) -> Boolean): T = try {
        withTimeout(timeoutMs) { first(test) }
    } catch (e: Exception) {
        throw AssertionError("No se ha cumplido a tiempo. Último valor: ${value.toString().take(3000)}", e)
    }

    private fun texts(state: BufferState?): List<String> = state?.lines?.map { it.text } ?: emptyList()

    private fun id(name: String) = BufferId.of("real", name)

    private val status = BufferId.status("real")

    private fun say(text: String) = println("RealTest: $text")

    /** Lo que la app enseña en «Mensajes del servidor» desde la última vez, sin el mensaje del día. */
    private fun console(who: String, e: ChatEngine, from: Int = 0): Int {
        val lines = e.buffer(status).value?.lines ?: emptyList()
        val fresh = lines.drop(from).filterNot { it.text.startsWith("-") }
        say("consola de $who: ${fresh.size} líneas nuevas")
        for (l in fresh.take(40)) say("  ${if (l.kind == LineKind.ERROR) "[error]" else "|"} ${l.text.take(300)}")
        return lines.size
    }

    @Test
    fun `dos personas en el servidor de verdad`() = runBlocking {
        assumeTrue(real != null)
        val start = System.currentTimeMillis()
        val me = "rogelio$tag"
        val her = "ana$tag"

        // Rogelio entra con un certificado creado en la app y con «iniciar sesión con el certificado» puesto. La
        // red no lo conoce (o ni siquiera tiene cuentas), y eso no puede impedir entrar.
        val rogelio = engine()
        val events = CopyOnWriteArrayList<EngineEvent>()
        val collector = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { rogelio.events.collect { events.add(it) } }
        rogelio.start()
        rogelio.loaded.await { it }
        val cert = rogelio.certs.create("Prueba")
        rogelio.completeOnboarding(me, net().copy(cert = cert.fp, saslExternal = true))
        val entered = rogelio.networks.await(45_000) { it.firstOrNull()?.state == ConnState.CONNECTED }.single()
        assertEquals(me, entered.nick)
        assertFalse(entered.oper)
        say("al entrar: historial=${entered.hasHistory} certificadoSinAlta=${entered.certUnknown} avisos=${events.filterIsInstance<EngineEvent.Message>().map { it.text }}")

        // El servidor ha visto ese certificado: en la propia ficha, pedida a mano, dice su huella, y es la que
        // enseña la app.
        rogelio.send(status, "WHOIS $me")
        rogelio.buffer(status).await { st -> texts(st).any { it.contains(cert.fp, ignoreCase = true) } }
        say("el servidor ve el certificado de la app: ${cert.fp.take(16)}…")
        var seen = console("rogelio", rogelio)

        // «Mensajes del servidor» es para leerlo una persona: lo que el servidor dice para el programa (qué admite,
        // con qué letras) no se enseña, y las cuentas de usuarios no llevan los números repetidos delante.
        val told = rogelio.buffer(status).value!!.lines
        assertTrue(texts(rogelio.buffer(status).value).toString(), told.none { it.text.contains("CHANTYPES=") || it.text.contains("PREFIX=(") })
        assertTrue(texts(rogelio.buffer(status).value).toString(), told.none { Regex("^\\d+ \\d+ ").containsMatchIn(it.text) })
        // Con «iniciar sesión con el certificado» puesto en una red sin cuentas no hay ningún error que dar: el
        // certificado se presenta igual (arriba se ha visto) y se explica sin alarma ni aviso en pantalla.
        if (told.any { it.text.startsWith("Esta red no ofrece iniciar sesión al conectar") }) {
            assertTrue(texts(rogelio.buffer(status).value).toString(), told.none { it.kind == LineKind.ERROR })
            assertTrue(events.toString(), events.none { it is EngineEvent.Message })
            say("la red no tiene cuentas: se dice sin alarma, y no hay ningún error al entrar")
        } else {
            say("la red tiene cuentas; al entrar ha dicho: ${told.filter { it.kind == LineKind.ERROR }.map { it.text }}")
        }

        // Ana, sin certificado.
        val ana = engine()
        ana.start()
        ana.loaded.await { it }
        ana.completeOnboarding(her, net())
        ana.networks.await(45_000) { it.firstOrNull()?.state == ConnState.CONNECTED }

        // Entrar: quien estrena el canal es su operador; la segunda ve a las dos.
        rogelio.join("real", channel)
        val mine = rogelio.buffer(id(channel)).await { it != null && it.joined && it.isOp }!!
        assertEquals(listOf(me), mine.users.map { it.nick })
        ana.join("real", channel)
        val hers = ana.buffer(id(channel)).await { it != null && it.users.size == 2 }!!
        assertEquals(listOf(me, her), hers.users.map { it.nick })
        assertTrue(hers.users.first().prefix.isNotEmpty())
        assertFalse(hers.isOp)
        rogelio.buffer(id(channel)).await { it!!.users.size == 2 }

        // Mensaje con mención: no leído y aviso en el otro lado; hora y matrícula del servidor.
        ana.send(id(channel), "hola $me, ¿qué tal?")
        val got = rogelio.buffer(id(channel)).await { texts(it).contains("hola $me, ¿qué tal?") }!!.lines.last { it.kind == LineKind.MSG }
        assertEquals(her, got.nick)
        assertTrue(got.highlight)
        assertTrue("el mensaje llega sin matrícula del servidor", got.msgid.isNotEmpty())
        val chat = rogelio.chats.await { list -> list.any { it.id == id(channel) && it.unread == 1 } }.first { it.id == id(channel) }
        assertEquals(1, chat.mentions)
        withTimeout(5000) { while (events.none { it is EngineEvent.Notify }) delay(10) }

        // Lo propio sale una sola vez, y el eco del servidor le pone la matrícula.
        rogelio.setActive(id(channel))
        rogelio.send(id(channel), "muy bien, aquí probando")
        rogelio.send(id(channel), "/me saluda con la mano")
        val after = rogelio.buffer(id(channel)).await { st -> st!!.lines.count { it.self && it.kind.isMessage && it.msgid.isNotEmpty() } == 2 }!!
        assertEquals(1, after.lines.count { it.text == "muy bien, aquí probando" })
        assertEquals(LineKind.ACTION, after.lines.last { it.self }.kind)
        ana.buffer(id(channel)).await { st -> st!!.lines.any { it.kind == LineKind.ACTION && it.text == "saluda con la mano" && it.nick == me } }

        // Tema, voz y expulsión.
        rogelio.send(id(channel), "/topic Canal de pruebas de Onda")
        ana.buffer(id(channel)).await { it!!.topic == "Canal de pruebas de Onda" }
        rogelio.setVoice(id(channel), her, true)
        ana.buffer(id(channel)).await { it!!.myPrefix == "+" }
        rogelio.buffer(id(channel)).await { st -> st!!.users.first { it.nick == her }.prefix == "+" }
        rogelio.kick(id(channel), her, "es una prueba")
        val kicked = ana.buffer(id(channel)).await { !it!!.joined }!!
        assertTrue(kicked.lines.last().text, kicked.lines.last().kind == LineKind.KICK && kicked.lines.last().text.contains("es una prueba"))
        rogelio.buffer(id(channel)).await { it!!.users.size == 1 }
        ana.rejoin(id(channel))
        ana.buffer(id(channel)).await { it!!.joined && it.users.size == 2 }

        // Privados en los dos sentidos.
        ana.openQuery("real", me)
        ana.send(id(me), "te escribo por privado")
        rogelio.chats.await { list -> list.any { it.kind == BufferKind.QUERY && it.title == her && it.unread == 1 } }
        rogelio.send(id(her), "recibido")
        ana.buffer(id(me)).await { texts(it) == listOf("te escribo por privado", "recibido") }
        val pm = rogelio.buffer(id(her)).await { st -> st!!.lines.count { it.self && it.msgid.isNotEmpty() } == 1 }!!
        assertEquals(listOf("te escribo por privado", "recibido"), texts(pm))

        // Ficha de una persona.
        rogelio.requestWhois("real", her)
        val whois = rogelio.whois.await { it != null && !it.loading }!!
        assertTrue(whois.toString(), whois.found && whois.nick == her && whois.channels.any { it.endsWith(channel) })
        assertTrue("la ficha no dice que su conexión va cifrada", whois.secure)

        // Lista de canales: hay redes que no la dan hasta llevar un rato conectado; entonces la app espera lo que
        // falte y la pide sola (y si ni así, lo explica).
        rogelio.requestList("real")
        val list = rogelio.channelLists.await(120_000) { it["real"]?.let { l -> !l.loading && (l.at != 0L || l.error.isNotEmpty()) } == true }["real"]!!
        if (list.error.isNotEmpty()) say("lista de canales: la red no la da y la app dice «${list.error}»")
        else {
            val entry = list.channels.first { it.name == channel }
            assertEquals(2, entry.users)
            assertEquals("Canal de pruebas de Onda", entry.topic)
            say("lista de canales: ${list.channels.size} canal(es)")
        }

        // Ausente y de vuelta.
        rogelio.setAway(true)
        rogelio.networks.await { it.single().away }
        rogelio.setAway(false)
        rogelio.networks.await { !it.single().away }

        // Cambio de apodo: se ve en el canal y el privado cambia de nombre.
        ana.send(id(channel), "/nick lucia$tag")
        rogelio.buffer(id(channel)).await { st -> st!!.users.any { it.nick == "lucia$tag" } }
        rogelio.chats.await { chats -> chats.any { it.kind == BufferKind.QUERY && it.title == "lucia$tag" } }
        assertTrue(events.any { it is EngineEvent.Renamed })
        seen = console("rogelio", rogelio, seen)

        // El canal guarda lo que se dice (en UnrealIRCd hay que pedírselo: modo +H, tantas líneas durante tanto
        // tiempo) y Rogelio se va. Lo que se escribe mientras tanto le llega al volver, sin repetir lo que ya tenía.
        rogelio.send(id(channel), "/mode +H 20:60")
        try {
            withTimeout(10_000) { rogelio.buffer(id(channel)).first { it!!.modes.containsKey('H') } }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            say("el canal no ha tomado el modo +H (hay servidores que guardan el historial sin pedírselo)")
        }
        rogelio.clearActive(id(channel))
        delay(1500)
        val before = rogelio.buffer(id(channel)).value!!.lines.count { it.kind.isMessage }
        rogelio.disconnect("real")
        rogelio.networks.await { it.single().state == ConnState.DISCONNECTED }
        delay(300)
        ana.send(id(channel), "uno mientras no estabas")
        ana.send(id(channel), "dos mientras no estabas, $me")
        ana.buffer(id(channel)).await { st -> st!!.lines.count { it.self && it.msgid.isNotEmpty() && it.text.contains("mientras") } == 2 }
        // La tercera conexión, pasado un minuto de la primera: el servidor no admite más de tres seguidas.
        val rest = 66_000 - (System.currentTimeMillis() - start)
        if (rest > 0) delay(rest)
        rogelio.connect("real")
        rogelio.networks.await(45_000) { it.single().state == ConnState.CONNECTED }
        val back = rogelio.buffer(id(channel)).await { st -> st!!.joined && st.lines.count { it.history } >= 2 }!!
        delay(1500)
        val final = rogelio.buffer(id(channel)).value!!
        assertEquals(texts(back).toString(), before + 2, final.lines.count { it.kind.isMessage })
        assertEquals(listOf("uno mientras no estabas", "dos mientras no estabas, $me"), final.lines.filter { it.history && it.kind.isMessage }.map { it.text })
        // Tus propias desconexiones y entradas no se cuentan como novedades, ni lo ya visto se repite.
        assertTrue(texts(final).toString(), final.lines.none { it.history && !it.kind.isMessage })
        assertEquals(texts(final).toString(), 1, final.lines.count { it.kind == LineKind.KICK })
        assertEquals(texts(final).toString(), 1, final.lines.count { it.kind == LineKind.TOPIC })
        val summary = rogelio.chats.value.first { it.id == id(channel) }
        assertEquals(2, summary.unread)
        assertEquals(1, summary.mentions)
        say("al volver: lo escrito mientras tanto ha llegado, sin repetir nada")
        // Con un privado abierto, volver no llena la consola de errores: este servidor no guarda los privados.
        console("rogelio", rogelio, seen)
        console("ana", ana)
        collector.cancel()
    }
}
