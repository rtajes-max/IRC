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
 * El motor contra un servidor Ergo de verdad (el programa que usa RogerNet). No se ejecuta en la comprobación
 * automática: solo si la variable ONDA_ERGO apunta a uno, p. ej. ONDA_ERGO=127.0.0.1:6667 (y, para probar el
 * cifrado, ONDA_ERGO_TLS=127.0.0.1:6697 con certificado propio).
 *
 * Los operadores por certificado necesitan además que el servidor los tenga dados de alta (sección «opers» de su
 * configuración, con la huella «certfp» de cada uno) y que la prueba tenga sus certificados, en PEM con la clave:
 *  - ONDA_ERGO_OPER=nombre:contraseña:/ruta/certificado.pem — un operador con «certfp» (y contraseña, o vacía).
 *  - ONDA_ERGO_OPER_AUTO=/ruta/certificado.pem — uno con «certfp» y «auto: true» (lo es nada más entrar).
 */
class ErgoTest {
    private val plain = System.getenv("ONDA_ERGO")
    private val secure = System.getenv("ONDA_ERGO_TLS")
    private val oper = System.getenv("ONDA_ERGO_OPER")
    private val operAuto = System.getenv("ONDA_ERGO_OPER_AUTO")
    private val engines = ArrayList<ChatEngine>()
    private val errors = CopyOnWriteArrayList<Throwable>()
    private val tag = (System.currentTimeMillis() % 100000).toString()
    private val channel = "#prueba$tag"

    private fun net(id: String = "ergo", nick: String = "", tls: Boolean = false, invalid: Boolean = false, account: String = "", password: String = ""): NetworkConfig {
        val (host, port) = (if (tls) secure!! else plain!!).split(':')
        return NetworkConfig(id = id, name = "Ergo", host = host, port = port.toInt(), tls = tls, nick = nick, allowInvalidCert = invalid, saslAccount = account, saslPassword = password)
    }

    private fun engine(storage: Storage = MemoryStorage(), tick: Long = ChatEngine.TICK): ChatEngine =
        ChatEngine(storage, retryDelays = longArrayOf(300, 600), tick = tick).also {
            it.onError = { e -> errors.add(e) }
            engines.add(it)
        }

    private suspend fun user(nick: String, network: NetworkConfig = net(), storage: Storage = MemoryStorage()): ChatEngine {
        val e = engine(storage)
        e.start()
        e.loaded.await { it }
        e.completeOnboarding(nick, network)
        e.networks.await(10_000) { it.firstOrNull()?.state == ConnState.CONNECTED }
        return e
    }

    @After
    fun close() {
        for (e in engines) e.shutdown()
        Thread.sleep(300)
        assertTrue("Fallos internos: $errors", errors.isEmpty())
    }

    private suspend fun <T> StateFlow<T>.await(timeoutMs: Long = 6000, test: (T) -> Boolean): T = try {
        withTimeout(timeoutMs) { first(test) }
    } catch (e: Exception) {
        throw AssertionError("No se ha cumplido a tiempo. Último valor: ${value.toString().take(3000)}", e)
    }

    private fun texts(state: BufferState?): List<String> = state?.lines?.map { it.text } ?: emptyList()

    private fun id(name: String) = BufferId.of("ergo", name)

    @Test
    fun `dos personas en un canal de un servidor real`() = runBlocking {
        assumeTrue(plain != null)
        val rogelio = user("rogelio$tag")
        val ana = user("ana$tag")
        val me = "rogelio$tag"
        val her = "ana$tag"
        val events = CopyOnWriteArrayList<EngineEvent>()
        val collector = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { rogelio.events.collect { events.add(it) } }

        // Entrar: el primero es operador; el segundo ve a los dos.
        rogelio.join("ergo", channel)
        val mine = rogelio.buffer(id(channel)).await { it != null && it.joined && it.isOp }!!
        assertEquals(listOf(me), mine.users.map { it.nick })
        ana.join("ergo", channel)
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
        assertTrue(got.msgid.isNotEmpty())
        val chat = rogelio.chats.await { it.single().unread == 1 }.single()
        assertEquals(1, chat.mentions)
        withTimeout(3000) { while (events.none { it is EngineEvent.Notify }) delay(10) }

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
        ana.openQuery("ergo", me)
        ana.send(id(me), "te escribo por privado")
        rogelio.chats.await { list -> list.any { it.kind == BufferKind.QUERY && it.title == her && it.unread == 1 } }
        rogelio.send(id(her), "recibido")
        ana.buffer(id(me)).await { texts(it) == listOf("te escribo por privado", "recibido") }
        val pm = rogelio.buffer(id(her)).await { st -> st!!.lines.count { it.self && it.msgid.isNotEmpty() } == 1 }!!
        assertEquals(listOf("te escribo por privado", "recibido"), texts(pm))

        // Ficha de una persona y lista de canales.
        rogelio.requestWhois("ergo", her)
        val whois = rogelio.whois.await { it != null && !it.loading }!!
        assertTrue(whois.toString(), whois.found && whois.nick == her && whois.channels.any { it.endsWith(channel) })
        rogelio.requestList("ergo")
        val list = rogelio.channelLists.await(10_000) { it["ergo"]?.at != 0L && it["ergo"]?.loading == false }["ergo"]!!
        val entry = list.channels.first { it.name == channel }
        assertEquals(2, entry.users)
        assertEquals("Canal de pruebas de Onda", entry.topic)

        // Ausente y de vuelta.
        rogelio.setAway(true)
        rogelio.networks.await { it.single().away }
        rogelio.setAway(false)
        rogelio.networks.await { !it.single().away }

        // Cambio de apodo: se ve en el canal y el privado cambia de nombre.
        ana.send(id(channel), "/nick lucia$tag")
        rogelio.buffer(id(channel)).await { st -> st!!.users.any { it.nick == "lucia$tag" } }
        rogelio.chats.await { list -> list.any { it.kind == BufferKind.QUERY && it.title == "lucia$tag" } }
        assertTrue(events.any { it is EngineEvent.Renamed })

        // Desconexión: lo que se dice mientras tanto llega al volver, sin repetir lo que ya estaba.
        rogelio.clearActive(id(channel))
        val before = rogelio.buffer(id(channel)).value!!.lines.count { it.kind.isMessage }
        rogelio.disconnect("ergo")
        rogelio.networks.await { it.single().state == ConnState.DISCONNECTED }
        delay(300)
        ana.send(id(channel), "uno mientras no estabas")
        ana.send(id(channel), "dos mientras no estabas, $me")
        ana.buffer(id(channel)).await { st -> st!!.lines.count { it.self && it.msgid.isNotEmpty() && it.text.contains("mientras") } == 2 }
        rogelio.connect("ergo")
        rogelio.networks.await(10_000) { it.single().state == ConnState.CONNECTED }
        val back = rogelio.buffer(id(channel)).await(10_000) { st -> st!!.joined && st.lines.count { it.history } >= 2 }!!
        delay(500)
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
        collector.cancel()
    }

    @Test
    fun `conexion cifrada y certificado no valido`() = runBlocking {
        assumeTrue(secure != null)
        // Con certificado propio y sin permiso: no conecta y lo explica.
        val strict = engine()
        strict.start()
        strict.loaded.await { it }
        strict.completeOnboarding("estricto$tag", net(tls = true))
        val failed = strict.networks.await(10_000) { it.firstOrNull()?.error?.isNotEmpty() == true }.single()
        assertEquals("El certificado de seguridad del servidor no es válido.", failed.error)
        strict.disconnect("ergo")

        // Con el permiso expreso del usuario para esa red, conecta cifrado.
        val relaxed = user("confiado$tag", net(tls = true, invalid = true))
        assertEquals(ConnState.CONNECTED, relaxed.networks.value.single().state)
    }

    @Test
    fun `identidad y apodo ocupado en un servidor real`() = runBlocking {
        assumeTrue(plain != null)
        val nick = "titular$tag"
        val spare = "suplente$tag"
        // Alguien tiene ya el apodo.
        val holder = user(nick)

        // Otra sesión lo quiere: entra con el de repuesto, con su ident y su nombre real, y se queda a la espera.
        val e = engine(tick = 400)
        e.start()
        e.loaded.await { it }
        e.updateSettings { it.copy(altNick = spare, username = "Jose.98", realname = "Rogelio, el del 3º") }
        e.completeOnboarding(nick, net())
        e.networks.await(10_000) { n -> n.firstOrNull()?.let { it.state == ConnState.CONNECTED && it.nick == spare && it.pendingNick == nick } == true }
        holder.requestWhois("ergo", spare)
        val whois = holder.whois.await { it != null && !it.loading && it.nick == spare }!!
        assertEquals(whois.toString(), "Rogelio, el del 3º", whois.realname)
        // El servidor puede anteponer «~» al ident cuando no lo ha comprobado, o imponer el suyo.
        println("ErgoTest: ident visto por los demás = ${whois.user}")

        // El titular se va sin que haya ningún canal en común (no se ve su salida): se descubre preguntando al
        // servidor de vez en cuando, y el apodo se recupera solo.
        holder.disconnect("ergo")
        e.networks.await(10_000) { n -> n.first().nick == nick && n.first().pendingNick.isEmpty() }

        // Reconectar estrena el nombre real nuevo.
        e.updateSettings { it.copy(realname = "Otro nombre") }
        e.reconnect()
        e.networks.await { it.first().state != ConnState.CONNECTED }
        e.networks.await(10_000) { it.first().state == ConnState.CONNECTED && it.first().nick == nick }
        val watcher = user("mirona$tag")
        watcher.requestWhois("ergo", nick)
        val after = watcher.whois.await { it != null && !it.loading && it.nick == nick }!!
        assertEquals(after.toString(), "Otro nombre", after.realname)
    }

    @Test
    fun `cuenta registrada con contrasena`() = runBlocking {
        assumeTrue(plain != null)
        val nick = "socio$tag"
        val first = user(nick)
        first.openQuery("ergo", "NickServ")
        first.send(id("NickServ"), "REGISTER clave-$tag-segura")
        first.buffer(id("NickServ")).await(10_000) { st -> st != null && st.lines.any { !it.self && it.text.contains("logged in", ignoreCase = true) } }
        first.disconnect("ergo")
        first.networks.await { it.single().state == ConnState.DISCONNECTED }

        // Otra sesión entra con la cuenta: el servidor la reconoce.
        val second = user(nick, net(account = nick, password = "clave-$tag-segura"))
        second.requestWhois("ergo", nick)
        val whois = second.whois.await { it != null && !it.loading }!!
        assertEquals(whois.toString(), nick, whois.account)

        // Con la contraseña mal: entra igualmente (sin cuenta) y avisa.
        val events = CopyOnWriteArrayList<EngineEvent>()
        val third = engine()
        val collector = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { third.events.collect { events.add(it) } }
        third.start()
        third.loaded.await { it }
        third.completeOnboarding("otro$tag", net(account = nick, password = "mal"))
        third.networks.await(15_000) { it.firstOrNull()?.state == ConnState.CONNECTED }
        withTimeout(3000) { while (events.none { it is EngineEvent.Message }) delay(10) }
        assertTrue(events.filterIsInstance<EngineEvent.Message>().first().text.contains("No se ha podido iniciar sesión"))
        collector.cancel()
    }

    @Test
    fun `cuenta que entra con un certificado creado en la app`() = runBlocking {
        assumeTrue(secure != null)
        val nick = "llave$tag"
        val pass = "clave-$tag-segura"
        // Una cuenta nueva, con su contraseña.
        val first = user(nick, net(tls = true, invalid = true))
        first.openQuery("ergo", "NickServ")
        first.send(id("NickServ"), "REGISTER $pass")
        first.buffer(id("NickServ")).await(10_000) { st -> st != null && st.lines.any { !it.self && it.text.contains("logged in", ignoreCase = true) } }
        first.disconnect("ergo")
        first.networks.await { it.single().state == ConnState.DISCONNECTED }

        // En otro aparato se crea un certificado y se pone en la red: el servidor aún no lo conoce, así que se
        // entra con la contraseña y la app ofrece darlo de alta en la cuenta.
        val e = engine()
        e.start()
        e.loaded.await { it }
        val cert = e.certs.create("Ergo")
        e.completeOnboarding(nick, net(tls = true, invalid = true, account = nick, password = pass).copy(cert = cert.fp, saslExternal = true))
        e.networks.await(15_000) { n -> n.firstOrNull()?.let { it.state == ConnState.CONNECTED && it.certUnknown } == true }
        e.openQuery("ergo", "NickServ")
        e.enrollCert("ergo")
        val said = e.buffer(id("NickServ")).await(10_000) { st -> st != null && st.lines.any { !it.self } }!!.lines.filter { !it.self }.map { it.text }
        println("ErgoTest: NickServ contesta al alta del certificado = $said")
        assertFalse(e.networks.await { !it.single().certUnknown }.single().certUnknown)

        // Ya sin contraseña guardada: al reconectar, la cuenta se abre con el certificado. Que el servidor lo
        // reconozca prueba también que la huella que enseña la app es la misma que calcula él.
        e.saveNetwork(e.config.value.networks.single().copy(saslPassword = ""))
        e.networks.await { it.single().state != ConnState.CONNECTED }
        e.networks.await(15_000) { it.single().state == ConnState.CONNECTED }
        val console = texts(e.buffer(BufferId.status("ergo")).await { st -> texts(st).any { it.contains("con tu certificado") } })
        assertTrue(console.toString(), console.any { it == "Has iniciado sesión como $nick con tu certificado." })
        assertFalse(e.networks.value.single().certUnknown)
        e.requestWhois("ergo", nick)
        val whois = e.whois.await { it != null && !it.loading && it.nick == nick }!!
        assertEquals(whois.toString(), nick, whois.account)

        // Un certificado que la cuenta no conoce no vale: se entra sin cuenta y se dice.
        val events = CopyOnWriteArrayList<EngineEvent>()
        val other = engine()
        val collector = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { other.events.collect { events.add(it) } }
        other.start()
        other.loaded.await { it }
        val unknown = other.certs.create("Otro")
        other.completeOnboarding("ajeno$tag", net(tls = true, invalid = true).copy(cert = unknown.fp, saslExternal = true))
        other.networks.await(15_000) { it.firstOrNull()?.state == ConnState.CONNECTED }
        withTimeout(3000) { while (events.none { it is EngineEvent.Message }) delay(10) }
        assertEquals("El servidor no ha reconocido tu certificado para iniciar sesión.", events.filterIsInstance<EngineEvent.Message>().first().text)
        collector.cancel()
    }

    @Test
    fun `operador de red reconocido por su certificado`() = runBlocking {
        assumeTrue(secure != null && oper != null)
        val (name, password, file) = oper!!.split(':', limit = 3)
        val events = CopyOnWriteArrayList<EngineEvent>()
        val e = engine()
        val collector = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { e.events.collect { events.add(it) } }
        e.start()
        e.loaded.await { it }
        val cert = e.certs.import(listOf(java.io.File(file).readText()), "Operador")
        val base = net(tls = true, invalid = true).copy(cert = cert.fp, operName = name, operPassword = password)

        // Con el certificado y sus datos de operador guardados en la red, lo es al poco de conectar, sin escribir nada.
        e.completeOnboarding("jefa$tag", base)
        val status = e.networks.await(15_000) { n -> n.firstOrNull()?.let { it.state == ConnState.CONNECTED && it.oper } == true }.single()
        assertTrue(status.canOper)
        val console = texts(e.buffer(BufferId.status("ergo")).await { st -> texts(st).contains(ChatEngine.OPER_GRANTED) })
        println("ErgoTest: al hacerse operador, el servidor dice = ${console.takeLast(6)}")

        // Lo deja y lo vuelve a pedir desde las opciones de la red. Ergo hace esperar unos segundos entre un OPER y
        // el siguiente: la app lo cuenta tal cual, sin darlo por un rechazo de los datos, y después vale.
        e.dropOper("ergo")
        e.networks.await { !it.single().oper }
        withTimeout(3000) { while (events.none { it == EngineEvent.Message(ChatEngine.OPER_GONE) }) delay(10) }
        e.requestOper("ergo")
        withTimeout(6000) { while (!e.networks.value.single().oper && events.none { it == EngineEvent.Message(ChatEngine.OPER_DENIED + ".") }) delay(10) }
        if (!e.networks.value.single().oper) {
            val refused = texts(e.buffer(BufferId.status("ergo")).value).last { it.startsWith(ChatEngine.OPER_DENIED) }
            println("ErgoTest: al pedirlo otra vez enseguida = $refused")
            assertTrue(refused, refused.endsWith("Con estos mismos datos te lo ha dado hace un momento: espera un poco y vuelve a pedirlo."))
            delay(10_500)
            e.requestOper("ergo")
        }
        e.networks.await { it.single().oper }
        withTimeout(3000) { while (events.none { it == EngineEvent.Message(ChatEngine.OPER_GRANTED) }) delay(10) }

        // El mismo nombre de operador sin su certificado: el servidor dice que no, y la app lo cuenta sin desconectar.
        val intruder = engine()
        val seen = CopyOnWriteArrayList<EngineEvent>()
        val watcher = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { intruder.events.collect { seen.add(it) } }
        intruder.start()
        intruder.loaded.await { it }
        val mine = intruder.certs.create("El mío")
        intruder.completeOnboarding("colado$tag", base.copy(cert = mine.fp))
        intruder.networks.await(15_000) { it.firstOrNull()?.state == ConnState.CONNECTED }
        withTimeout(8000) { while (seen.none { it == EngineEvent.Message(ChatEngine.OPER_DENIED + ".") }) delay(10) }
        assertFalse(intruder.networks.value.single().oper)
        assertEquals(ConnState.CONNECTED, intruder.networks.value.single().state)
        collector.cancel()
        watcher.cancel()
    }

    @Test
    fun `operador que lo es nada mas entrar con su certificado`() = runBlocking {
        assumeTrue(secure != null && operAuto != null)
        val e = engine()
        e.start()
        e.loaded.await { it }
        val cert = e.certs.import(listOf(java.io.File(operAuto!!).readText()), "Automático")
        // Ni nombre ni contraseña de operador: al servidor le basta el certificado.
        e.completeOnboarding("auto$tag", net(tls = true, invalid = true).copy(cert = cert.fp))
        val status = e.networks.await(15_000) { n -> n.firstOrNull()?.let { it.state == ConnState.CONNECTED && it.oper } == true }.single()
        assertFalse(status.canOper)
        assertTrue(texts(e.buffer(BufferId.status("ergo")).await { st -> texts(st).contains(ChatEngine.OPER_GRANTED) }).contains(ChatEngine.OPER_GRANTED))

        // Sin el certificado, el mismo usuario es uno más.
        val plainUser = user("llano$tag", net(tls = true, invalid = true))
        delay(1500)
        assertFalse(plainUser.networks.value.single().oper)
    }
}
