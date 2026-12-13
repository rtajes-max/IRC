package es.rogertp.onda.core

import es.rogertp.onda.core.engine.FakeIrcd
import es.rogertp.onda.core.irc.IrcClient
import es.rogertp.onda.core.irc.Pace
import es.rogertp.onda.core.model.NetworkConfig
import es.rogertp.onda.core.net.SocketTransports
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/** El ritmo al que la app escribe al servidor: rápido donde se puede y sin pasarse donde expulsan por inundar. */
class PaceTest {
    private val ircd = FakeIrcd()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun close() {
        scope.cancel()
        ircd.close()
    }

    @Test
    fun `cada tipo de servidor tiene su ritmo`() {
        assertSame(Pace.ERGO, Pace.of("ergo-v2.19.1"))
        assertSame(Pace.ERGO, Pace.of("oragono-2.6.1"))
        assertSame(Pace.STRICT, Pace.of("u2.10.12.19"))
        assertSame(Pace.STRICT, Pace.of("u2.10.12.10+snircd(1.3.4a)"))
        assertSame(Pace.STRICT, Pace.of("bahamut-2.2.4"))
        assertSame(Pace.STRICT, Pace.of("2.11.2p3"))
        assertSame(Pace.NORMAL, Pace.of("hybrid-8.2.43"))
        assertSame(Pace.NORMAL, Pace.of("InspIRCd-4"))
        assertSame(Pace.NORMAL, Pace.of("UnrealIRCd-6.1.10"))
        assertSame(Pace.NORMAL, Pace.of("solanum-1.0-dev"))
        assertSame(Pace.NORMAL, Pace.of(""))
    }

    @Test
    fun `las lineas largas cuestan mas donde el servidor las cobra`() {
        val short = "PRIVMSG #canal :hola"
        val long = "PRIVMSG #canal :" + "ñ".repeat(200) // 400 bytes de texto
        assertEquals(1000, Pace.NORMAL.cost(short))
        assertEquals(1000 + 4 * 1000, Pace.NORMAL.cost(long))
        assertEquals(2000, Pace.STRICT.cost(short))
        assertEquals(2000 + 3 * 1000, Pace.STRICT.cost(long))
        assertEquals(500, Pace.ERGO.cost(short))
        assertEquals(500, Pace.ERGO.cost(long))
    }

    /** Conecta un cliente y espera a que el servidor termine de saludar. */
    private fun client(): IrcClient = runBlocking {
        val ready = CompletableDeferred<Unit>()
        val c = IrcClient(
            NetworkConfig(id = "p", name = "Pruebas", host = "127.0.0.1", port = ircd.port, tls = false),
            "rogelio", "onda", "Rogelio", SocketTransports, scope, Dispatchers.IO,
            object : IrcClient.Listener {
                override fun onReady(client: IrcClient) {
                    ready.complete(Unit)
                }
            },
        )
        c.start()
        withTimeout(5000) { ready.await() }
        c
    }

    /** Las líneas `PRIVMSG`/`MODE`/`CHATHISTORY`… que llegan al servidor, con el momento (ms desde [since]). */
    private fun arrivals(count: Int, since: Long, timeoutMs: Long = 8000): List<Pair<String, Long>> {
        val out = ArrayList<Pair<String, Long>>()
        val end = System.currentTimeMillis() + timeoutMs
        while (out.size < count) {
            val left = end - System.currentTimeMillis()
            val line = (if (left > 0) ircd.received.poll(left, TimeUnit.MILLISECONDS) else null) ?: break
            if (line.startsWith("PRIVMSG") || line.startsWith("MODE") || line.startsWith("CHATHISTORY")) out.add(line to System.currentTimeMillis() - since)
        }
        return out
    }

    @Test
    fun `en un servidor corriente van cinco seguidas y luego una por segundo, lo urgente primero y lo de fondo al final`() {
        ircd.version = "UnrealIRCd-6.1.10"
        val c = client()
        assertSame(Pace.NORMAL, c.pace)
        val t0 = System.currentTimeMillis()
        for (i in 1..5) c.send("PRIVMSG #canal :$i")
        val burst = arrivals(5, t0)
        assertEquals(listOf("1", "2", "3", "4", "5"), burst.map { it.first.substringAfter(':') })
        assertTrue(burst.toString(), burst.last().second < 500)

        // Con el cupo gastado: lo urgente no espera a nadie, y lo de fondo sale cuando ya no queda nada de la persona.
        val t1 = System.currentTimeMillis()
        c.send("PRIVMSG #canal :6")
        Thread.sleep(50)
        c.sendLater("MODE #fondo")
        c.send("PRIVMSG #canal :7")
        c.sendNow("PRIVMSG #canal :urgente")
        val rest = arrivals(4, t1)
        assertEquals(listOf("urgente", "6", "7", "MODE #fondo"), rest.map { it.first.substringAfter(':') })
        assertTrue(rest.toString(), rest[0].second < 400)
        assertTrue(rest.toString(), rest[1].second in 600..1600)
        assertTrue(rest.toString(), rest[2].second - rest[1].second in 700..1600)
        assertTrue(rest.toString(), rest[3].second - rest[2].second in 700..1600)
    }

    @Test
    fun `en Ergo el historial no espera y lo demas va a dos por segundo`() {
        val c = client()
        assertSame(Pace.ERGO, c.pace)
        val t0 = System.currentTimeMillis()
        for (i in 1..7) c.send("PRIVMSG #canal :$i")
        for (i in 1..10) c.send("CHATHISTORY LATEST #canal$i * 100")
        val got = arrivals(17, t0)
        assertEquals(17, got.size)
        // Cinco mensajes de golpe y dos más a medio segundo cada uno; después, todo el historial seguido.
        assertTrue(got.toString(), got.first { it.first.endsWith(":5") }.second < 400)
        val seventh = got.first { it.first.endsWith(":7") }.second
        assertTrue(got.toString(), seventh in 700..1700)
        assertTrue(got.toString(), got.last().first.startsWith("CHATHISTORY") && got.last().second - seventh < 400)
    }
}
