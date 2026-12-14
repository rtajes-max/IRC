package es.rogertp.onda.core.engine

import es.rogertp.onda.core.model.AppConfig
import es.rogertp.onda.core.model.BufferId
import es.rogertp.onda.core.model.BufferKind
import es.rogertp.onda.core.model.BufferState
import es.rogertp.onda.core.model.ConnState
import es.rogertp.onda.core.model.LineKind
import es.rogertp.onda.core.model.NetworkConfig
import es.rogertp.onda.core.model.Settings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

class ChatEngineTest {
    private val ircd = FakeIrcd()
    private val storage = MemoryStorage()
    private val engines = ArrayList<ChatEngine>()
    private val errors = CopyOnWriteArrayList<Throwable>()

    private fun network(autojoin: List<String> = listOf("#general")) =
        NetworkConfig(id = "pruebas", name = "Pruebas", host = "127.0.0.1", port = ircd.port, tls = false, autojoin = autojoin)

    private fun engine(tick: Long = ChatEngine.TICK): ChatEngine = ChatEngine(storage, retryDelays = longArrayOf(150, 300), tick = tick).also {
        it.onError = { e -> errors.add(e) }
        engines.add(it)
    }

    /** Un motor ya conectado como «rogelio» y dentro de #general. */
    private fun connected(net: NetworkConfig = network()): ChatEngine = runBlocking {
        val e = engine()
        e.start()
        e.loaded.await { it }
        e.completeOnboarding("rogelio", net)
        e.networks.await { it.firstOrNull()?.state == ConnState.CONNECTED }
        if (net.autojoin.isNotEmpty()) e.buffer(GENERAL).await { it != null && it.users.size == 5 }
        e
    }

    private suspend fun <T> StateFlow<T>.await(timeoutMs: Long = 5000, test: (T) -> Boolean): T = try {
        withTimeout(timeoutMs) { first(test) }
    } catch (e: Exception) {
        throw AssertionError("No se ha cumplido a tiempo. Último valor: $value", e)
    }

    private fun test(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
        runBlocking { block() }
    }

    private fun texts(state: BufferState?): List<String> = state?.lines?.map { it.text } ?: emptyList()

    @After
    fun tearDown() {
        for (e in engines) e.shutdown()
        ircd.close()
        assertTrue("Fallos internos del motor: $errors", errors.isEmpty())
    }

    @Test
    fun `la bienvenida conecta, entra en el canal y lo deja guardado`() = test {
        val e = connected()
        val status = e.networks.value.single()
        assertEquals("rogelio", status.nick)
        assertTrue(status.hasHistory)
        val chat = e.chats.value.single()
        assertEquals("#general", chat.title)
        assertEquals(BufferKind.CHANNEL, chat.kind)
        assertTrue(chat.joined)
        val state = e.buffer(GENERAL).value!!
        assertEquals(listOf("Roger", "ana", "pepe", "luis", "rogelio"), state.users.map { it.nick })
        assertEquals(listOf("~", "@", "+", "", ""), state.users.map { it.prefix })
        assertEquals("Tema de #general", state.topic)
        assertTrue(state.connected && state.joined)
        e.buffer(GENERAL).await { it?.modes?.keys == setOf('n', 't') }
        val saved = Json.decodeFromString<AppConfig>(awaitFile(ChatEngine.CONFIG) { it.contains("onboarded\":true") })
        assertEquals("rogelio", saved.settings.nick)
        assertEquals(listOf("#general"), saved.networks.single().autojoin)
    }

    private fun awaitFile(name: String, test: (String) -> Boolean): String {
        val end = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < end) {
            storage.read(name)?.let { if (test(it)) return it }
            Thread.sleep(20)
        }
        throw AssertionError("No se ha guardado $name como se esperaba: ${storage.read(name)}")
    }

    @Test
    fun `los mensajes de otros cuentan como no leidos y las menciones avisan`() = test {
        val e = connected()
        val events = CopyOnWriteArrayList<EngineEvent>()
        val collector = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { e.events.collect { events.add(it) } }
        val s = ircd.session()
        s.send(":ana!a@casa PRIVMSG #general :hola a todos")
        s.send(":ana!a@casa PRIVMSG #general :rogelio: ¿estás?")
        s.send(":pepe!p@bar PRIVMSG #general :\u0001ACTION saluda\u0001")
        val state = e.buffer(GENERAL).await { it!!.lines.count { l -> l.kind.isMessage } == 3 }!!
        val lines = state.lines.filter { it.kind.isMessage }
        assertEquals(listOf("hola a todos", "rogelio: ¿estás?", "saluda"), lines.map { it.text })
        assertEquals(listOf("@", "@", "+"), lines.map { it.prefix })
        assertEquals(listOf(false, true, false), lines.map { it.highlight })
        assertEquals(LineKind.ACTION, lines[2].kind)
        val chat = e.chats.await { it.single().unread == 3 }.single()
        assertEquals(1, chat.mentions)
        assertEquals("saluda", chat.lastText)
        assertEquals("pepe", chat.lastNick)
        withTimeout(3000) { while (events.none { it is EngineEvent.Notify }) kotlinx.coroutines.delay(10) }
        val notify = events.filterIsInstance<EngineEvent.Notify>().single()
        assertEquals("ana", notify.nick)
        assertFalse(notify.isPrivate)

        // Al abrir el chat se dan por leídos, y la marca queda antes del primer mensaje nuevo.
        e.setActive(GENERAL)
        e.chats.await { it.single().unread == 0 && it.single().mentions == 0 }
        val opened = e.buffer(GENERAL).value!!
        assertTrue(opened.readMarker < lines[0].id)
        s.send(":luis!l@casa PRIVMSG #general :otro más")
        e.buffer(GENERAL).await { texts(it).contains("otro más") }
        // (La lista de chats se publica un instante después que el chat: se espera a que lo refleje.)
        assertEquals(0, e.chats.await { it.single().lastText == "otro más" }.single().unread)
        e.clearActive(GENERAL)
        e.buffer(GENERAL).await { it!!.readMarker == it.lines.last().id }
        collector.cancel()
    }

    @Test
    fun `lo que envias se ve una sola vez aunque el servidor lo devuelva`() = test {
        val e = connected()
        e.setActive(GENERAL)
        e.send(GENERAL, "hola, soy nuevo")
        e.send(GENERAL, "/me saluda")
        ircd.expect("el mensaje") { it == "PRIVMSG #general :hola, soy nuevo" }
        ircd.expect("la acción") { it == "PRIVMSG #general :\u0001ACTION saluda\u0001" }
        val state = e.buffer(GENERAL).await { st -> st!!.lines.count { it.self && it.kind.isMessage && it.msgid.isNotEmpty() } == 2 }!!
        val mine = state.lines.filter { it.self && it.kind.isMessage }
        assertEquals(listOf("hola, soy nuevo", "saluda"), mine.map { it.text })
        assertEquals(listOf(LineKind.MSG, LineKind.ACTION), mine.map { it.kind })
        assertEquals(0, e.chats.await { it.single().lastText == "saluda" }.single().unread)
    }

    @Test
    fun `un privado nuevo abre su chat y avisa`() = test {
        val e = connected()
        val events = CopyOnWriteArrayList<EngineEvent>()
        val collector = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { e.events.collect { events.add(it) } }
        ircd.session().send(":Marta!m@casa PRIVMSG rogelio :¿tienes un momento?")
        val chats = e.chats.await { it.size == 2 }
        val chat = chats.first { it.kind == BufferKind.QUERY }
        assertEquals("Marta", chat.title)
        assertEquals(1, chat.unread)
        assertEquals(0, chat.mentions) // «mención» es cosa de canales: en un privado basta el contador
        withTimeout(3000) { while (events.none { it is EngineEvent.Notify }) kotlinx.coroutines.delay(10) }
        assertTrue(events.filterIsInstance<EngineEvent.Notify>().single().isPrivate)
        // Contestar desde ese chat.
        e.send(chat.id, "sí, dime")
        ircd.expect("la respuesta") { it == "PRIVMSG Marta :sí, dime" }
        collector.cancel()
    }

    @Test
    fun `entradas, salidas, expulsiones y cambios de modo actualizan la gente`() = test {
        val e = connected()
        val s = ircd.session()
        s.send(":eva!e@casa JOIN #general")
        s.send(":ana!a@casa MODE #general +v eva")
        s.send(":ana!a@casa MODE #general +o-v rogelio pepe")
        s.send(":luis!l@casa PART #general :me voy")
        s.send(":pepe!p@bar QUIT :Quit: hasta luego")
        s.send(":ana!a@casa NICK anita")
        val state = e.buffer(GENERAL).await { st -> st!!.users.any { it.nick == "anita" } }!!
        assertEquals(listOf("Roger", "anita", "rogelio", "eva"), state.users.map { it.nick })
        assertEquals(listOf("~", "@", "@", "+"), state.users.map { it.prefix })
        assertEquals("@", state.myPrefix)
        assertTrue(state.isOp)
        val t = texts(state)
        assertTrue(t.toString(), t.contains("eva ha entrado"))
        assertTrue(t.toString(), t.contains("luis ha salido (me voy)"))
        assertTrue(t.toString(), t.contains("pepe se ha desconectado (hasta luego)"))
        assertTrue(t.toString(), t.contains("ana ahora es anita"))
        assertTrue(t.toString(), t.any { it.contains("operador") })

        s.send(":anita!a@casa KICK #general rogelio :pórtate bien")
        val out = e.buffer(GENERAL).await { !it!!.joined }!!
        assertTrue(texts(out).takeLast(4).toString(), texts(out).last().contains("anita te ha expulsado de #general (pórtate bien)"))
        e.chats.await { !it.single().joined }
        e.rejoin(GENERAL)
        e.buffer(GENERAL).await { it!!.joined && it.users.size == 5 }
    }

    @Test
    fun `las ordenes de siempre funcionan`() = test {
        val e = connected()
        val events = CopyOnWriteArrayList<EngineEvent>()
        val collector = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { e.events.collect { events.add(it) } }
        e.send(GENERAL, "/join #musica")
        ircd.expect("JOIN") { it == "JOIN #musica" }
        e.chats.await { list -> list.any { it.title == "#musica" && it.users == 5 } }
        withTimeout(3000) { while (events.none { it is EngineEvent.OpenChat }) kotlinx.coroutines.delay(10) }
        assertEquals(BufferId.of("pruebas", "#musica"), events.filterIsInstance<EngineEvent.OpenChat>().first().buffer)
        awaitFile(ChatEngine.CONFIG) { it.contains("#musica") }

        e.send(GENERAL, "/msg ana hola ana")
        ircd.expect("PRIVMSG") { it == "PRIVMSG ana :hola ana" }
        e.chats.await { list -> list.any { it.title == "ana" } }

        e.send(GENERAL, "/nick roger2")
        ircd.expect("NICK") { it == "NICK roger2" }
        e.networks.await { it.single().nick == "roger2" }
        e.buffer(GENERAL).await { it!!.myNick == "roger2" && it.users.any { u -> u.nick == "roger2" } }

        e.send(GENERAL, "/op pepe luis")
        ircd.expect("MODE") { it == "MODE #general +oo pepe luis" }
        e.send(GENERAL, "/kick pepe por pesado")
        ircd.expect("KICK") { it == "KICK #general pepe :por pesado" }
        e.send(GENERAL, "/away comiendo")
        e.networks.await { it.single().away }
        e.send(GENERAL, "/back")
        e.networks.await { !it.single().away }
        e.send(GENERAL, "/topic Tema nuevo")
        ircd.expect("TOPIC") { it == "TOPIC #general :Tema nuevo" }
        e.send(GENERAL, "//no es una orden")
        ircd.expect("texto con barra") { it == "PRIVMSG #general :/no es una orden" }
        e.send(GENERAL, "/kick")
        e.buffer(GENERAL).await { texts(it).any { t -> t.startsWith("Así se usa: /kick") } }

        e.send(BufferId.of("pruebas", "#musica"), "/part")
        ircd.expect("PART") { it == "PART #musica" }
        e.chats.await { list -> list.none { it.title == "#musica" } }
        assertNull(e.buffer(BufferId.of("pruebas", "#musica")).value)
        awaitFile(ChatEngine.CONFIG) { !it.contains("#musica") }
        collector.cancel()
    }

    @Test
    fun `si el servidor corta, se reconecta solo y vuelve a los canales`() = test {
        val e = connected()
        ircd.sessions.single().close()
        e.networks.await { it.single().state != ConnState.CONNECTED }
        assertFalse(e.buffer(GENERAL).await { !it!!.connected }!!.connected)
        e.networks.await { it.single().state == ConnState.CONNECTED }
        val state = e.buffer(GENERAL).await { it!!.connected && it.joined && it.users.size == 5 }!!
        assertEquals("rogelio", state.myNick)
        assertEquals(1, e.chats.value.size)
    }

    @Test
    fun `desconectar a mano no reconecta, y conectar vuelve a entrar`() = test {
        val e = connected()
        e.disconnect("pruebas")
        ircd.expect("QUIT") { it.startsWith("QUIT") }
        e.networks.await { it.single().state == ConnState.DISCONNECTED && it.single().retryAt == 0L }
        kotlinx.coroutines.delay(500)
        assertEquals(ConnState.DISCONNECTED, e.networks.value.single().state)
        e.connect("pruebas")
        e.networks.await { it.single().state == ConnState.CONNECTED }
        e.buffer(GENERAL).await { it!!.joined && it.users.size == 5 }
    }

    @Test
    fun `desconectar a mano se recuerda al volver a abrir la app`() = test {
        val first = connected()
        first.disconnect("pruebas")
        ircd.expect("la despedida") { it.startsWith("QUIT") }
        first.networks.await { it.single().state == ConnState.DISCONNECTED && !it.single().wanted }
        // Era la única red: sus chats siguen a la vista, para leerlos y poder volver a conectar.
        assertFalse(first.networks.value.single().aside)
        assertEquals(listOf("#general"), first.chats.value.map { it.title })
        awaitFile(ChatEngine.STATE) { it.contains("\"off\":[\"pruebas\"]") }
        first.shutdown()
        val accepted = ircd.accepted.get()

        // Otra sesión de la app: no conecta sola, ni al volver internet, ni al ponerla en primer plano.
        val second = engine()
        second.start()
        second.loaded.await { it }
        second.networkChanged(true)
        second.resume()
        kotlinx.coroutines.delay(500)
        assertEquals(accepted, ircd.accepted.get())
        val status = second.networks.value.single()
        assertEquals(ConnState.DISCONNECTED, status.state)
        assertFalse(status.wanted)
        assertEquals(listOf("#general"), second.chats.value.map { it.title })

        // Al pedirlo conecta y vuelve al canal, y eso también se recuerda.
        second.connect("pruebas")
        second.networks.await { it.single().state == ConnState.CONNECTED }
        second.buffer(GENERAL).await { it!!.joined }
        awaitFile(ChatEngine.STATE) { !it.contains("\"off\"") }
        second.shutdown()
        val third = engine()
        third.start()
        third.networks.await { it.singleOrNull()?.state == ConnState.CONNECTED }
    }

    /** El servidor tarda [delayMs] en atender la despedida de [session]; devuelve cuántas conexiones llevaba aceptadas al atenderla. */
    private fun slowGoodbye(session: FakeIrcd.Session, delayMs: Long): java.util.concurrent.atomic.AtomicInteger {
        val acceptedThen = java.util.concurrent.atomic.AtomicInteger(-1)
        ircd.intercept = { s, line ->
            if (s === session && line.startsWith("QUIT")) {
                kotlin.concurrent.thread {
                    Thread.sleep(delayMs)
                    acceptedThen.set(ircd.accepted.get())
                    ircd.taken.clear()
                    s.close()
                }
                true
            } else {
                false
            }
        }
        return acceptedThen
    }

    @Test
    fun `volver a conectar nada mas desconectar espera a que termine la despedida`() = test {
        val e = connected()
        // El servidor tarda en atender la despedida (los de verdad frenan a quien acaba de mandar muchas órdenes)
        // y, hasta entonces, sigue viendo el apodo ocupado.
        ircd.taken.add("rogelio")
        val released = slowGoodbye(ircd.session(), 800)
        val accepted = ircd.accepted.get()
        e.disconnect("pruebas")
        e.networks.await { it.single().state == ConnState.DISCONNECTED }
        e.connect("pruebas")
        e.networks.await { it.single().state == ConnState.CONNECTING }
        // Para quien mira la pantalla todo eso es inmediato: no ha esperado al servidor.
        assertEquals(-1, released.get())

        e.networks.await { it.single().state == ConnState.CONNECTED }
        // La conexión nueva no se abrió hasta que el servidor soltó la anterior, así que se entra con el apodo
        // de siempre, sin pasar por el de repuesto.
        assertEquals(accepted, released.get())
        assertEquals(accepted + 1, ircd.accepted.get())
        assertEquals("rogelio", e.networks.value.single().nick)
        assertTrue(ircd.received.none { it == "NICK rogelio_" })
        e.buffer(GENERAL).await { it!!.joined && it.myNick == "rogelio" }

        // Si se desconecta mientras se esperaba, ya no se llega a abrir otra conexión.
        val again = slowGoodbye(ircd.session(), 300)
        e.disconnect("pruebas")
        e.connect("pruebas")
        e.networks.await { it.single().state == ConnState.CONNECTING }
        e.disconnect("pruebas")
        e.networks.await { it.single().let { n -> n.state == ConnState.DISCONNECTED && !n.wanted } }
        withTimeout(5000) { while (again.get() < 0) kotlinx.coroutines.delay(20) }
        kotlinx.coroutines.delay(300)
        assertEquals(accepted + 1, ircd.accepted.get())
        assertEquals(ConnState.DISCONNECTED, e.networks.value.single().state)
    }

    private fun other() = NetworkConfig(id = "otra", name = "Otra", host = "127.0.0.1", port = ircd.port, tls = false, autojoin = listOf("#musica"))

    /** Dos redes en marcha a la vez: «pruebas» con #general y «otra» con #musica. */
    private suspend fun twoNetworks(): ChatEngine {
        val e = connected()
        e.saveNetwork(other())
        e.networks.await { list -> list.size == 2 && list.all { it.state == ConnState.CONNECTED } }
        e.buffer(MUSICA).await { it?.joined == true }
        assertEquals(setOf("#general", "#musica"), e.chats.value.map { it.title }.toSet())
        return e
    }

    private fun ChatEngine.status(id: String) = networks.value.first { it.id == id }

    @Test
    fun `cambiar de red sale de la anterior y la deja guardada pero apartada`() = test {
        val first = twoNetworks()

        // Como al elegir otro servidor en mIRC: se despide de la que estaba y solo queda la elegida.
        first.switchTo("otra")
        ircd.expect("la despedida de la red anterior") { it.startsWith("QUIT") }
        first.networks.await { list -> list.first { it.id == "pruebas" }.let { it.state == ConnState.DISCONNECTED && !it.wanted && it.aside } }
        assertEquals(ConnState.CONNECTED, first.status("otra").state)
        assertFalse(first.status("otra").aside)
        first.chats.await { list -> list.map { it.title } == listOf("#musica") }
        assertEquals(2, first.config.value.networks.size)
        awaitFile(ChatEngine.STATE) { it.contains("\"off\":[\"pruebas\"]") && it.contains("\"aside\":[\"pruebas\"]") }
        first.shutdown()
        val accepted = ircd.accepted.get()

        // Al volver a abrir la app solo conecta la red en la que se estaba.
        val second = engine()
        second.start()
        second.networks.await { list -> list.firstOrNull { it.id == "otra" }?.state == ConnState.CONNECTED }
        second.buffer(MUSICA).await { it?.joined == true }
        kotlinx.coroutines.delay(300)
        assertEquals(accepted + 1, ircd.accepted.get())
        assertTrue(second.status("pruebas").let { it.aside && !it.wanted && it.state == ConnState.DISCONNECTED })
        assertEquals(listOf("#musica"), second.chats.value.map { it.title })

        // Volver a la primera: sale de la otra y entra de nuevo en sus canales.
        second.switchTo("pruebas")
        ircd.expect("la despedida de la otra") { it.startsWith("QUIT") }
        second.buffer(GENERAL).await { it?.joined == true }
        second.networks.await { list -> list.first { it.id == "otra" }.let { it.state == ConnState.DISCONNECTED && it.aside } }
        second.chats.await { list -> list.map { it.title } == listOf("#general") }

        // «Conectar también»: las dos a la vez y las dos a la vista.
        second.connect("otra")
        second.buffer(MUSICA).await { it?.joined == true }
        second.chats.await { list -> list.map { it.title }.toSet() == setOf("#general", "#musica") }
        assertTrue(second.networks.value.all { it.wanted && !it.aside })

        // Desconectar una mientras la otra sigue: se aparta. Desconectar la última: sus chats se quedan a la vista.
        second.disconnect("otra")
        second.chats.await { list -> list.map { it.title } == listOf("#general") }
        second.disconnect("pruebas")
        second.networks.await { list -> list.all { it.state == ConnState.DISCONNECTED && !it.wanted } }
        assertFalse(second.status("pruebas").aside)
        assertTrue(second.status("otra").aside)
        assertEquals(listOf("#general"), second.chats.value.map { it.title })

        // Volver a conectar la que se ve no trae de vuelta la apartada.
        second.connect("pruebas")
        second.buffer(GENERAL).await { it?.joined == true }
        assertEquals(listOf("#general"), second.chats.value.map { it.title })
        assertTrue(second.status("otra").let { it.aside && !it.wanted })

        // Si se elimina la red en la que se estaba, se enseña lo que queda (sin conectarlo).
        second.removeNetwork("pruebas")
        second.networks.await { it.size == 1 }
        second.chats.await { list -> list.map { it.title } == listOf("#musica") }
        assertTrue(second.status("otra").let { !it.aside && !it.wanted })
    }

    @Test
    fun `desconectar todo deja a la vista las redes que estaban en marcha`() = test {
        val first = twoNetworks()
        first.disconnectAll()
        first.networks.await { list -> list.all { it.state == ConnState.DISCONNECTED && !it.wanted } }
        assertTrue(first.networks.value.none { it.aside })
        assertEquals(setOf("#general", "#musica"), first.chats.value.map { it.title }.toSet())
        awaitFile(ChatEngine.STATE) { it.contains("\"off\":[\"pruebas\",\"otra\"]") && !it.contains("\"aside\"") }
        first.shutdown()
        val accepted = ircd.accepted.get()

        val second = engine()
        second.start()
        second.loaded.await { it }
        kotlinx.coroutines.delay(400)
        assertEquals(accepted, ircd.accepted.get())
        assertEquals(setOf("#general", "#musica"), second.chats.value.map { it.title }.toSet())
        assertTrue(second.networks.value.none { it.wanted || it.aside })

        // La orden /quit de toda la vida también se recuerda.
        second.connect("pruebas")
        second.buffer(GENERAL).await { it?.joined == true }
        second.send(GENERAL, "/quit hasta mañana")
        ircd.expect("la despedida") { it == "QUIT :hasta mañana" }
        second.networks.await { list -> list.first { it.id == "pruebas" }.let { it.state == ConnState.DISCONNECTED && !it.wanted } }
        awaitFile(ChatEngine.STATE) { it.contains("\"pruebas\"") && it.contains("\"off\"") }
    }

    @Test
    fun `apodo ocupado, cuenta y servidor sordo`() = test {
        ircd.taken.add("rogelio")
        val e = connected(network().copy(saslAccount = "cuenta", saslPassword = "secreto"))
        assertEquals("rogelio_", e.networks.value.single().nick)
        assertEquals("cuenta\u0000cuenta\u0000secreto", String(Base64.getDecoder().decode(ircd.saslPayload), Charsets.UTF_8))
        assertEquals("rogelio_", e.buffer(GENERAL).value!!.myNick)

        // El servidor deja de contestar: al comprobar la conexión se da por perdida y se reintenta.
        kotlinx.coroutines.delay(400)
        ircd.deaf = true
        ircd.intercept = { _, _ -> true }
        e.networkChanged(true)
        e.networks.await(15_000) { it.single().state != ConnState.CONNECTED }
        ircd.deaf = false
        ircd.intercept = { _, _ -> false }
        e.networks.await(10_000) { it.single().state == ConnState.CONNECTED }
    }

    @Test
    fun `sin red se nota enseguida y al volver se reconecta sola`() = test {
        val e = connected()
        kotlinx.coroutines.delay(400)
        // El móvil se queda sin red: lo que se mande ya no llega a ningún sitio.
        ircd.deaf = true
        ircd.intercept = { _, _ -> true }
        e.networkChanged(false)
        val lost = e.networks.await(10_000) { it.single().state == ConnState.DISCONNECTED }.single()
        assertEquals(ChatEngine.WAITING_NETWORK, e.networks.await { it.single().error.isNotEmpty() }.single().error)
        assertEquals(0L, lost.retryAt)
        // Mientras no haya red no se insiste.
        kotlinx.coroutines.delay(1_200)
        assertEquals(ConnState.DISCONNECTED, e.networks.value.single().state)
        assertEquals(0L, e.networks.value.single().retryAt)

        ircd.deaf = false
        ircd.intercept = { _, _ -> false }
        e.networkChanged(true)
        e.networks.await(10_000) { it.single().state == ConnState.CONNECTED }
        e.buffer(GENERAL).await { it!!.joined && it.users.size == 5 }
    }

    @Test
    fun `el historial del servidor rellena lo que falta sin repetir`() = test {
        val base = System.currentTimeMillis() - 3_600_000
        val before = listOf(Triple("ana", "primero", base), Triple("pepe", "segundo", base + 1000), Triple("ana", "rogelio: tercero", base + 2000))
        ircd.history["#general"] = before
        val e = connected()
        val notified = ArrayList<EngineEvent.Notify>()
        val job = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { e.events.collect { if (it is EngineEvent.Notify) notified.add(it) } }
        val state = e.buffer(GENERAL).await { it!!.lines.count { l -> l.history } == 3 }!!
        val old = state.lines.filter { it.history }
        assertEquals(listOf("primero", "segundo", "rogelio: tercero"), old.map { it.text })
        assertEquals(listOf(base, base + 1000, base + 2000), old.map { it.time })
        // Lo que se dijo antes de entrar es contexto: se ve (con la mención marcada) pero no cuenta como pendiente.
        assertTrue(old.last().highlight)
        kotlinx.coroutines.delay(200)
        assertEquals(0, e.chats.value.single().unread)
        assertEquals(0, e.chats.value.single().mentions)
        assertTrue(notified.isEmpty())

        // Se corta la conexión y, mientras, hablan en el canal: al volver llega lo de antes y lo nuevo.
        val now = System.currentTimeMillis()
        ircd.history["#general"] = before + listOf(Triple("pepe", "cuarto", now), Triple("ana", "rogelio, ¿sigues ahí?", now + 10))
        ircd.sessions.single().close()
        e.networks.await { it.single().state != ConnState.CONNECTED }
        e.networks.await { it.single().state == ConnState.CONNECTED }
        ircd.expect("CHATHISTORY con fecha") { it.startsWith("CHATHISTORY LATEST #general timestamp=") }
        val after = e.buffer(GENERAL).await { it!!.lines.count { l -> l.history } == 5 }!!
        assertEquals(listOf("primero", "segundo", "rogelio: tercero", "cuarto", "rogelio, ¿sigues ahí?"), after.lines.filter { it.history }.map { it.text })
        val chat = e.chats.await { it.single().unread == 2 }.single()
        assertEquals(1, chat.mentions)
        assertEquals("rogelio, ¿sigues ahí?", chat.lastText)
        kotlinx.coroutines.delay(100)
        assertEquals(listOf("rogelio, ¿sigues ahí?"), notified.map { it.text })
        job.cancel()
    }

    @Test
    fun `lo que paso mientras no estabas se cuenta sin cambiar nada de ahora`() = test {
        val base = System.currentTimeMillis() - 3_600_000
        ircd.history["#general"] = listOf(Triple("ana", "hola a todos", base + 1000), Triple("marta", "ya me voy", base + 4000))
        ircd.pastEvents["#general"] = listOf(
            base to ":rogelio!u@host QUIT :Connection closed",
            base + 500 to ":marta!m@casa JOIN #general",
            base + 2000 to ":ana!u@host TOPIC #general :Tema de ayer",
            base + 3000 to ":ana!u@host MODE #general +o marta",
            base + 3500 to ":marta!m@casa NICK martita",
            base + 5000 to ":martita!m@casa PART #general :Hasta luego",
            base + 6000 to ":ana!u@host KICK #general luis :por pesado",
            base + 7000 to ":pepe!u@host QUIT :Quit: a dormir",
            base + 8000 to ":rogelio!u@host JOIN #general",
            base + 9000 to ":ana!u@host INVITE rogelio #otro",
        )
        val e = connected()
        val events = ArrayList<EngineEvent>()
        val job = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { e.events.collect { events.add(it) } }
        val state = e.buffer(GENERAL).await { st -> st!!.lines.count { it.history } == 9 }!!
        assertEquals(
            listOf(
                "marta ha entrado", "hola a todos", "ana ha cambiado el tema: Tema de ayer", "ana da op a marta (+o)",
                "marta ahora es martita", "ya me voy", "martita ha salido (Hasta luego)", "ana ha expulsado a luis (por pesado)", "pepe se ha desconectado (a dormir)",
            ),
            state.lines.filter { it.history }.map { it.text },
        )
        // Entradas y salidas antiguas son «ruido» como las de ahora; tus propias idas y venidas no salen.
        assertEquals(listOf(LineKind.JOIN, LineKind.NICK, LineKind.PART, LineKind.QUIT), state.lines.filter { it.history && it.noise }.map { it.kind })
        assertTrue(state.lines.none { it.history && it.self })
        // Nada de eso cambia lo de ahora: ni el tema, ni quién está, ni quién manda; ni cuenta como pendiente.
        assertEquals("Tema de #general", state.topic)
        assertEquals(listOf("Roger", "ana", "pepe", "luis", "rogelio"), state.users.map { it.nick })
        assertEquals("@", state.users.first { it.nick == "ana" }.prefix)
        assertTrue(state.joined)
        kotlinx.coroutines.delay(200)
        assertEquals(0, e.chats.value.single().unread)
        assertEquals("ana ha expulsado a luis (por pesado)", e.chats.value.single().lastText)
        assertTrue(events.toString(), events.none { it is EngineEvent.Message || it is EngineEvent.Notify })
        job.cancel()
    }

    @Test
    fun `al volver a abrir la app siguen los chats, las lineas y lo no leido`() = test {
        val first = connected()
        val s = ircd.session()
        first.setActive(GENERAL)
        s.send(":ana!a@casa PRIVMSG #general :leído")
        first.buffer(GENERAL).await { texts(it).contains("leído") }
        first.clearActive(GENERAL)
        first.buffer(GENERAL).await { it!!.readMarker != Long.MAX_VALUE }
        kotlinx.coroutines.delay(50)
        s.send(":ana!a@casa PRIVMSG #general :sin leer, rogelio")
        s.send(":Marta!m@casa PRIVMSG rogelio :privado pendiente")
        first.chats.await { list -> list.size == 2 && list.all { it.unread == 1 } }
        first.send(GENERAL, "mío")
        first.buffer(GENERAL).await { st -> st!!.lines.any { it.self && it.msgid.isNotEmpty() } }
        first.persistNow()
        awaitFile(ChatEngine.STATE) { it.contains("Marta") && it.contains("lastRead") }
        val end = System.currentTimeMillis() + 3000
        while ((storage.lines[GENERAL]?.size ?: 0) < 3 && System.currentTimeMillis() < end) Thread.sleep(20)
        first.shutdown()
        ircd.close()

        // Otra sesión de la app, sin servidor: lo guardado se ve igual.
        val second = engine()
        second.start()
        second.loaded.await { it }
        assertTrue(second.config.value.onboarded)
        val chats = second.chats.await { it.size == 2 }
        val general = chats.first { it.title == "#general" }
        val marta = chats.first { it.title == "Marta" }
        assertEquals(1, general.unread)
        assertEquals(1, general.mentions)
        assertEquals(1, marta.unread)
        assertEquals("mío", general.lastText)
        assertTrue(general.lastSelf)
        val state = second.buffer(GENERAL).await { it != null }!!
        assertEquals(listOf("leído", "sin leer, rogelio", "mío"), state.lines.map { it.text })
        val unreadLine = state.lines.first { it.text.startsWith("sin leer") }
        assertTrue(state.readMarker < unreadLine.id)
        assertTrue(state.readMarker >= state.lines.first().id)
    }

    @Test
    fun `si la red no da la lista a quien acaba de llegar se espera y se pide sola`() = test {
        // UnrealIRCd, tal como viene: la lista solo se da a quien lleva un rato conectado.
        ircd.listAfter = 2
        val e = connected()
        e.requestList("pruebas")
        val waiting = e.channelLists.await { (it["pruebas"]?.retryAt ?: 0L) != 0L }["pruebas"]!!
        assertTrue(waiting.loading)
        assertEquals("", waiting.error)
        assertEquals(2, waiting.need)
        assertTrue("faltan ${waiting.retryAt - System.currentTimeMillis()} ms", waiting.retryAt - System.currentTimeMillis() in 1..3000)
        // Se cuenta con palabras propias; lo que dice el servidor («orden desconocida») no se enseña tal cual.
        val console = e.buffer(STATUS).await { st -> texts(st).any { it.contains("no da la lista de canales hasta llevar 2 s conectado") } }
        assertTrue(texts(console).toString(), texts(console).none { it.contains("You must be connected") })
        assertTrue(texts(e.buffer(GENERAL).value).none { it.contains("You must be connected") })
        // Pedirla otra vez mientras tanto no cambia nada: no se le insiste al servidor.
        e.requestList("pruebas")
        val list = e.channelLists.await(8000) { it["pruebas"]?.at != 0L && it["pruebas"]?.loading == false }["pruebas"]!!
        assertEquals(listOf("#musica", "#general", "#vacio"), list.channels.map { it.name })
        assertEquals(0L, list.retryAt)
        assertEquals("", list.error)
        assertEquals(2, ircd.received.count { it == "LIST" })
    }

    @Test
    fun `una lista de canales rechazada se explica y no se insiste`() = test {
        val e = connected()
        // El servidor sigue negándose después de esperar: se pide dos veces y ahí queda, con lo que dice.
        ircd.listRefusal = "421 LIST :You must be connected for at least 1 seconds before you can use this command"
        e.requestList("pruebas")
        var failed = e.channelLists.await(8000) { it["pruebas"]?.error?.isNotEmpty() == true }["pruebas"]!!
        assertFalse(failed.loading)
        assertEquals(0L, failed.retryAt)
        assertEquals("Esta red no deja pedir la lista de canales ahora. El servidor dice: You must be connected for at least 1 seconds before you can use this command", failed.error)
        assertEquals(2, ircd.received.count { it == "LIST" })

        // «Usado hace poco»: no hay que esperar al plazo para saberlo.
        ircd.received.clear()
        ircd.listRefusal = "263 LIST :This command could not be completed because it has been used recently, and is rate-limited"
        e.requestList("pruebas")
        failed = e.channelLists.await(3000) { it["pruebas"]?.error?.startsWith("La red pide esperar") == true }["pruebas"]!!
        assertFalse(failed.loading)
        assertEquals(1, ircd.received.count { it == "LIST" })

        // La orden está desactivada en esa red: no habla de esperar, así que no se espera.
        ircd.received.clear()
        ircd.listRefusal = "421 LIST :This command is disabled by the network administrator"
        e.requestList("pruebas")
        failed = e.channelLists.await(3000) { it["pruebas"]?.error?.endsWith("disabled by the network administrator") == true }["pruebas"]!!
        assertEquals(0L, failed.retryAt)
        delay(300)
        assertEquals(1, ircd.received.count { it == "LIST" })

        // Y cuando el servidor vuelve a darla, llega como siempre.
        ircd.listRefusal = null
        e.requestList("pruebas")
        val list = e.channelLists.await { it["pruebas"]?.at != 0L && it["pruebas"]?.loading == false && it["pruebas"]?.error == "" }["pruebas"]!!
        assertEquals(3, list.channels.size)
    }

    @Test
    fun `la consola no ensena lo que el servidor dice para la app`() = test {
        ircd.intercept = { session, line ->
            if (line.startsWith("USER ")) {
                session.num("265", "1 2 :Usuarios locales actuales: 1, máximo: 2")
                session.num("266", "1 2 :Usuarios globales actuales: 1, máximo: 2")
            }
            false
        }
        val e = connected()
        val console = texts(e.buffer(STATUS).await { st -> texts(st).any { it.startsWith("Usuarios globales") } })
        assertTrue(console.toString(), console.contains("Usuarios locales actuales: 1, máximo: 2"))
        assertTrue(console.toString(), console.none { it.contains("PREFIX=") || it.contains("biklmnopstv") || it.startsWith("1 2") })
        // Lo que dicen esas líneas sí se aprovecha: los rangos de la red son los que anuncia.
        assertTrue(e.buffer(GENERAL).value!!.users.any { it.prefix.isNotEmpty() })
    }

    @Test
    fun `lista de canales e informacion de una persona`() = test {
        val e = connected()
        e.requestList("pruebas")
        val list = e.channelLists.await { it["pruebas"]?.at != 0L && it["pruebas"]?.loading == false }["pruebas"]!!
        assertEquals(listOf("#musica", "#general", "#vacio"), list.channels.map { it.name })
        assertEquals("Música", list.channels[0].topic)
        assertEquals(30, list.channels[0].users)

        e.requestWhois("pruebas", "ana")
        val w = e.whois.await { it != null && !it.loading }!!
        assertTrue(w.found)
        assertEquals("usuario", w.user)
        assertEquals("casa.example", w.host)
        assertEquals("Nombre Real", w.realname)
        assertEquals(listOf("@#general", "+#musica"), w.channels)
        assertEquals("cuenta_ana", w.account)
        assertEquals(120L, w.idleSeconds)
        assertTrue(w.secure)
        e.requestWhois("pruebas", "nadie")
        assertFalse(e.whois.await { it != null && it.nick == "nadie" && !it.loading }!!.found)
    }

    @Test
    fun `no poder entrar en un canal se explica en el propio chat`() = test {
        val e = connected()
        e.openTarget("pruebas", "#prohibido")
        val id = BufferId.of("pruebas", "#prohibido")
        val state = e.buffer(id).await { it != null && !it.joined }!!
        assertEquals(listOf("No puedes entrar en #prohibido: estás vetado."), texts(state))
        e.chats.await { list -> list.any { it.id == id } }
        e.closeChat(id)
        e.chats.await { list -> list.none { it.id == id } }
    }

    @Test
    fun `silenciar e ignorar`() = test {
        val e = connected()
        val events = CopyOnWriteArrayList<EngineEvent>()
        val collector = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { e.events.collect { events.add(it) } }
        e.setMuted(GENERAL, true)
        e.chats.await { it.single().muted }
        e.setIgnored("pepe", true)
        e.config.await { "pepe" in it.settings.ignore }
        val s = ircd.session()
        s.send(":pepe!p@bar PRIVMSG #general :rogelio no me leas")
        s.send(":ana!a@casa PRIVMSG #general :rogelio, mira")
        e.buffer(GENERAL).await { texts(it).contains("rogelio, mira") }
        assertFalse(texts(e.buffer(GENERAL).value).contains("rogelio no me leas"))
        kotlinx.coroutines.delay(100)
        assertTrue(events.none { it is EngineEvent.Notify })
        assertEquals(Settings().copy(nick = "rogelio", muted = listOf(GENERAL.toString()), ignore = listOf("pepe")), e.config.value.settings)
        collector.cancel()
    }

    @Test
    fun `la identidad se manda al conectar y el apodo de repuesto se usa mientras el tuyo esta ocupado`() = test {
        ircd.taken.add("rogelio")
        val e = engine()
        e.start()
        e.loaded.await { it }
        // Aunque lo guardado traiga cosas raras, al servidor solo llega lo que cualquier servidor acepta.
        e.updateSettings { it.copy(altNick = "roge", username = "José.98!", realname = " Rogelio, el del 3º\n") }
        e.completeOnboarding("rogelio", network())
        ircd.expect("USER") { it == "USER Jose.98 0 * :Rogelio, el del 3º" }
        e.networks.await { it.firstOrNull()?.state == ConnState.CONNECTED }
        assertEquals("roge", e.networks.value.single().nick)
        e.buffer(GENERAL).await { it != null && it.users.size == 5 && it.myNick == "roge" }
        e.buffer(STATUS).await { texts(it).any { t -> t.startsWith("El apodo «rogelio» está ocupado: de momento eres «roge».") } }

        // Quien lo tenía se va (lo normal: era nuestra conexión anterior, que el servidor da por muerta): se recupera solo.
        ircd.taken.clear()
        ircd.session().send(":rogelio!u@host QUIT :Ping timeout: 120 seconds")
        ircd.expect("NICK") { it == "NICK rogelio" }
        e.networks.await { it.single().nick == "rogelio" }
        e.buffer(GENERAL).await { it!!.myNick == "rogelio" && texts(it).contains("Ahora tu apodo es rogelio") }
    }

    @Test
    fun `sin apodo de repuesto se prueba con una raya y se recupera preguntando al servidor`() = test {
        ircd.taken.add("rogelio")
        val e = engine(tick = 150)
        e.start()
        e.loaded.await { it }
        e.completeOnboarding("rogelio", network(autojoin = emptyList()))
        e.networks.await { it.firstOrNull()?.state == ConnState.CONNECTED }
        assertEquals("rogelio_", e.networks.value.single().nick)
        // Mientras siga ocupado solo se pregunta, sin intentar cogerlo.
        ircd.expect("ISON") { it == "ISON rogelio" }
        ircd.expect("ISON otra vez") { it == "ISON rogelio" }
        assertEquals("rogelio_", e.networks.value.single().nick)
        assertTrue(ircd.received.none { it.startsWith("NICK rogelio") && it != "NICK rogelio_" })

        ircd.taken.clear()
        ircd.expect("NICK") { it == "NICK rogelio" }
        e.networks.await { it.single().nick == "rogelio" }
        // Ni las preguntas ni sus respuestas se enseñan, y una vez recuperado se deja de preguntar.
        val console = texts(e.buffer(STATUS).value)
        assertTrue("$console", console.none { it == "rogelio" || it.isBlank() })
        kotlinx.coroutines.delay(200)
        ircd.received.clear()
        kotlinx.coroutines.delay(500)
        assertTrue(ircd.received.none { it.startsWith("ISON") })
    }

    @Test
    fun `cambiar a un apodo ocupado avisa y se coge cuando queda libre, y pedir otro a mano manda`() = test {
        val e = connected()
        val events = CopyOnWriteArrayList<EngineEvent>()
        val collector = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { e.events.collect { events.add(it) } }
        ircd.taken.add("EpOs")
        e.setNick("EpOs")
        ircd.expect("NICK") { it == "NICK EpOs" }
        withTimeout(3000) { while (events.none { it is EngineEvent.Message }) kotlinx.coroutines.delay(10) }
        assertEquals("rogelio", e.networks.value.single().nick)
        assertEquals("EpOs", e.config.await { it.settings.nick == "EpOs" }.settings.nick)

        ircd.taken.clear()
        val s = ircd.session()
        s.send(":EpOs!u@host NICK EpOs|fuera")
        ircd.expect("NICK al quedar libre") { it == "NICK EpOs" }
        e.networks.await { it.single().nick == "EpOs" }

        // Con /nick se pide otro apodo solo para ahora: el motor ya no intenta volver al de los ajustes.
        ircd.taken.add("EpOs")
        e.setNick("rogelio")
        e.networks.await { it.single().nick == "rogelio" }
        e.setNick("EpOs")
        ircd.expect("NICK ocupado") { it == "NICK EpOs" }
        e.send(GENERAL, "/nick invitado")
        e.networks.await { it.single().nick == "invitado" }
        ircd.taken.clear()
        ircd.received.clear()
        s.send(":EpOs!u@host QUIT :adiós")
        kotlinx.coroutines.delay(400)
        assertEquals("invitado", e.networks.value.single().nick)
        assertTrue(ircd.received.none { it.startsWith("NICK") })
        collector.cancel()
    }

    @Test
    fun `reconectar estrena el ident y el nombre real nuevos`() = test {
        val e = connected()
        ircd.expect("USER") { it == "USER onda 0 * :Usuario de Onda IRC" }
        e.updateSettings { it.copy(username = "epos", realname = "El de siempre", quitMessage = "Vuelvo enseguida") }
        e.reconnect()
        ircd.expect("QUIT") { it == "QUIT :Vuelvo enseguida" }
        ircd.expect("USER") { it == "USER epos 0 * :El de siempre" }
        e.networks.await { it.single().state == ConnState.CONNECTED }
        val state = e.buffer(GENERAL).await { it!!.connected && it.joined && it.users.size == 5 }!!
        assertEquals("rogelio", state.myNick)
    }

    companion object {
        val GENERAL = BufferId.of("pruebas", "#general")
        val MUSICA = BufferId.of("otra", "#musica")
        val STATUS = BufferId.status("pruebas")
    }
}
