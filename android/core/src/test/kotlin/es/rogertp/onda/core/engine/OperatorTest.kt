package es.rogertp.onda.core.engine

import es.rogertp.onda.core.cert.FakeBox
import es.rogertp.onda.core.cert.SecretBox
import es.rogertp.onda.core.cert.Secrets
import es.rogertp.onda.core.model.BufferId
import es.rogertp.onda.core.model.BufferState
import es.rogertp.onda.core.model.ConnState
import es.rogertp.onda.core.model.LineKind
import es.rogertp.onda.core.model.NetworkConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Certificados de cliente y operadores de red: el certificado de la red se presenta al conectar, sirve para
 * iniciar sesión en la cuenta (SASL EXTERNAL) y para que el servidor dé el estado de operador.
 *
 * El servidor de pruebas escucha por TLS, pide certificado al cliente y contesta a OPER como UnrealIRCd o
 * como Ergo, que no dicen lo mismo.
 */
class OperatorTest {
    private var storage = MemoryStorage()
    private val engines = ArrayList<ChatEngine>()
    private val servers = ArrayList<FakeIrcd>()
    private val errors = CopyOnWriteArrayList<Throwable>()
    private val events = CopyOnWriteArrayList<EngineEvent>()

    private fun ircd(tls: Boolean = true, sasl: String = "PLAIN,EXTERNAL"): FakeIrcd =
        FakeIrcd("server-time message-tags multi-prefix echo-message" + (if (sasl.isEmpty()) "" else " sasl=$sasl"), tls).also { servers.add(it) }

    private fun network(ircd: FakeIrcd, tls: Boolean = true) =
        NetworkConfig(id = "pruebas", name = "Pruebas", host = "127.0.0.1", port = ircd.port, tls = tls, allowInvalidCert = true)

    private fun engine(secrets: SecretBox? = null, silence: Long = ChatEngine.OPER_SILENCE): ChatEngine =
        ChatEngine(storage, retryDelays = longArrayOf(150, 300), secrets = secrets, operDelay = OPER_DELAY, operSilence = silence).also {
        it.onError = { e -> errors.add(e) }
        engines.add(it)
    }

    private suspend fun <T> StateFlow<T>.await(timeoutMs: Long = 5000, test: (T) -> Boolean): T = try {
        withTimeout(timeoutMs) { first(test) }
    } catch (e: Exception) {
        throw AssertionError("No se ha cumplido a tiempo. Último valor: $value", e)
    }

    private suspend fun until(what: String, test: () -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (!test()) {
            if (System.currentTimeMillis() > end) throw AssertionError("No ha pasado a tiempo: $what")
            delay(10)
        }
    }

    private fun test(block: suspend CoroutineScope.() -> Unit) {
        runBlocking {
            block()
            // Lo que sigue escuchando los avisos del motor no debe dejar la prueba esperando.
            coroutineContext.cancelChildren()
        }
    }

    /** Arranca el motor, lo deja conectado como «rogelio» a esa red y va apuntando sus avisos. */
    private suspend fun CoroutineScope.connect(e: ChatEngine, net: NetworkConfig) {
        launch(start = CoroutineStart.UNDISPATCHED) { e.events.collect { events.add(it) } }
        e.start()
        e.loaded.await { it }
        e.completeOnboarding("rogelio", net)
        e.networks.await { it.firstOrNull()?.state == ConnState.CONNECTED }
    }

    private fun texts(state: BufferState?): List<String> = state?.lines?.map { it.text } ?: emptyList()

    private suspend fun console(e: ChatEngine, test: (List<String>) -> Boolean): List<String> = texts(e.buffer(STATUS).await { test(texts(it)) })

    private fun awaitFile(name: String, test: (String) -> Boolean): String {
        val end = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < end) {
            storage.read(name)?.let { if (test(it)) return it }
            Thread.sleep(20)
        }
        throw AssertionError("No se ha guardado $name como se esperaba: ${storage.read(name)}")
    }

    private fun opers(ircd: FakeIrcd): List<String> = ircd.received.filter { it.startsWith("OPER") }

    /**
     * Los errores que hay en la consola cuando ya ha llegado todo lo que el servidor dice al entrar: tras una ida y
     * vuelta con él (entrar en un canal y recibir quién hay) y una línea más en la consola, que sale detrás de todo
     * lo anterior.
     */
    private suspend fun errorsAfterEntering(e: ChatEngine): List<String> {
        e.join("pruebas", "#sala")
        e.buffer(BufferId.of("pruebas", "#sala")).await { it != null && it.users.isNotEmpty() }
        e.send(STATUS, "PING fin")
        console(e) { it.contains("→ PING fin") }
        return e.buffer(STATUS).value!!.lines.filter { it.kind == LineKind.ERROR }.map { it.text }
    }

    @After
    fun tearDown() {
        for (e in engines) e.shutdown()
        for (s in servers) s.close()
        assertTrue("Fallos internos del motor: $errors", errors.isEmpty())
    }

    // ───────────────────────── operadores ─────────────────────────

    @Test
    fun `presenta el certificado de la red y pide el estado de operador al entrar`() = test {
        val ircd = ircd().also { it.unreal = true }
        val e = engine()
        val cert = e.certs.create("Operador")
        ircd.opers["Rogelio"] = FakeIrcd.Oper(certfp = cert.fp)
        connect(e, network(ircd).copy(cert = cert.fp, operName = "Rogelio"))

        val status = e.networks.await { it.single().oper }.single()
        assertTrue(status.canOper)
        assertEquals(cert.fp, ircd.session().certfp)
        // Con el certificado basta el nombre: no viaja ninguna contraseña.
        assertEquals(listOf("OPER Rogelio"), opers(ircd))
        val lines = console(e) { it.contains(ChatEngine.OPER_GRANTED) && it.any { t -> t.startsWith("Avisos del servidor") } }
        assertTrue(lines.contains("Avisos del servidor que recibes como operador: +bBcdfkqsSoO"))
        assertEquals(1, lines.count { it == ChatEngine.OPER_GRANTED })
        // Al entrar solo, se cuenta en la consola y sin avisos en pantalla.
        assertTrue(events.none { it is EngineEvent.Message })
    }

    @Test
    fun `sin certificado en la red no se presenta ninguno`() = test {
        val ircd = ircd()
        val e = engine()
        e.certs.create("Uno que no es de esta red")
        connect(e, network(ircd))
        assertNull(ircd.session().certfp)
        delay(OPER_DELAY * 3)
        assertTrue(opers(ircd).isEmpty())
        assertFalse(e.networks.value.single().canOper)
    }

    @Test
    fun `si el servidor da el estado al ver el certificado, no se pide`() = test {
        val ircd = ircd()
        val e = engine()
        val cert = e.certs.create("Operador")
        ircd.opers["auto"] = FakeIrcd.Oper(certfp = cert.fp, auto = true)
        connect(e, network(ircd).copy(cert = cert.fp, operName = "auto"))
        e.networks.await { it.single().oper }
        delay(OPER_DELAY * 4)
        assertTrue("No había que pedirlo: ${opers(ircd)}", opers(ircd).isEmpty())
        assertEquals(1, console(e) { it.contains(ChatEngine.OPER_GRANTED) }.count { it == ChatEngine.OPER_GRANTED })
    }

    @Test
    fun `un rechazo que el servidor solo dice con un aviso tambien se cuenta y no se repite`() = test {
        // UnrealIRCd no manda número de error si la clase de operador está mal puesta en el servidor o si exige otra
        // conexión: solo un aviso. En RogerNet, además, en español: no se puede adivinar por el texto.
        val ircd = ircd().also { it.unreal = true }
        val e = engine(silence = 500)
        val cert = e.certs.create("Operador")
        ircd.opers["Rogelio"] = FakeIrcd.Oper(certfp = cert.fp)
        ircd.operNotice = "*** ERROR: Hay una clase de operador (oper::operclass) que no existe en tu bloque oper."
        connect(e, network(ircd).copy(cert = cert.fp, operName = "Rogelio"))

        val text = console(e) { it.any { t -> t.startsWith(ChatEngine.OPER_DENIED) } }.first { it.startsWith(ChatEngine.OPER_DENIED) }
        assertEquals(
            "El servidor no te ha dado el estado de operador. Ha dicho: «ERROR: Hay una clase de operador (oper::operclass) que no existe en tu bloque oper». " +
                "No se volverá a pedir al conectar hasta que cambies esos datos o escribas /oper.",
            text,
        )
        assertEquals(LineKind.ERROR, e.buffer(STATUS).value!!.lines.first { it.text == text }.kind)
        until("el aviso en pantalla") { events.contains(EngineEvent.Message("El servidor no te ha dado el estado de operador.")) }
        assertFalse(e.networks.value.single().oper)
        assertEquals(1, opers(ircd).size)

        // Al reconectar no se le insiste al servidor.
        ircd.session().close()
        until("la reconexión") { ircd.accepted.get() == 2 }
        e.networks.await { it.single().state == ConnState.CONNECTED }
        ircd.session()
        delay(OPER_DELAY * 4)
        assertEquals(1, opers(ircd).size)

        // Si el servidor no dice nada de nada, se cuenta eso y no se da por rechazado: puede ser solo un retraso.
        events.clear()
        ircd.operNotice = ""
        e.send(STATUS, "/oper")
        console(e) { it.contains("El servidor no ha contestado a tu petición de operador.") }
        until("el aviso en pantalla") { events.contains(EngineEvent.Message("El servidor no ha contestado a tu petición de operador.")) }
        assertEquals(2, opers(ircd).size)

        // Y cuando el servidor ya lo da, vale como siempre.
        ircd.operNotice = null
        e.send(STATUS, "/oper")
        e.networks.await { it.single().oper }
        assertEquals(3, opers(ircd).size)
        delay(700)
        assertEquals(1, texts(e.buffer(STATUS).value).count { it.startsWith(ChatEngine.OPER_DENIED) })
    }

    @Test
    fun `un rechazo se explica y no se repite en cada reconexion`() = test {
        for (unreal in listOf(true, false)) {
            val ircd = ircd().also { it.unreal = unreal }
            val e = engine()
            val cert = e.certs.create("Operador")
            // El servidor tiene apuntada otra huella.
            ircd.opers["Rogelio"] = FakeIrcd.Oper(certfp = "0".repeat(64))
            val net = network(ircd).copy(cert = cert.fp, operName = "Rogelio")
            connect(e, net)

            val said = if (unreal) "Password Incorrect" else "No O-lines for your host"
            val text = console(e) { it.any { t -> t.startsWith(ChatEngine.OPER_DENIED) } }.first { it.startsWith(ChatEngine.OPER_DENIED) }
            assertEquals(
                "El servidor no te ha dado el estado de operador ($said). Comprueba con quien administra la red tu nombre de operador y que la huella de tu " +
                    "certificado es la que tiene dada de alta. No se volverá a pedir al conectar hasta que cambies esos datos o escribas /oper.",
                text,
            )
            assertEquals(LineKind.ERROR, e.buffer(STATUS).value!!.lines.first { it.text == text }.kind)
            assertFalse(e.networks.value.single().oper)
            until("el aviso en pantalla") { events.contains(EngineEvent.Message("El servidor no te ha dado el estado de operador.")) }
            assertEquals(1, opers(ircd).size)

            // Se corta la conexión y el motor vuelve a entrar: con los mismos datos no insiste.
            ircd.session().close()
            until("la reconexión") { ircd.accepted.get() == 2 }
            e.networks.await { it.single().state == ConnState.CONNECTED }
            ircd.session()
            delay(OPER_DELAY * 4)
            assertEquals(1, opers(ircd).size)

            // Al cambiar los datos se pide con los nuevos, sin reconectar.
            e.saveNetwork(net.copy(operPassword = "nueva"))
            until("el OPER con los datos nuevos") { opers(ircd).size == 2 }
            assertEquals("OPER Rogelio nueva", opers(ircd).last())
            assertEquals(2, ircd.accepted.get())

            e.shutdown()
            events.clear()
            storage = MemoryStorage()
        }
    }

    @Test
    fun `si el servidor hace esperar para volver a pedirlo, no lo toma por un rechazo de los datos`() = test {
        val ircd = ircd()
        val e = engine()
        val cert = e.certs.create("Operador")
        ircd.opers["jefe"] = FakeIrcd.Oper(certfp = cert.fp)
        connect(e, network(ircd).copy(cert = cert.fp, operName = "jefe"))
        e.networks.await { it.single().oper }

        // Lo deja y lo vuelve a pedir enseguida. Ergo hace esperar unos segundos entre un OPER y el siguiente.
        e.dropOper("pruebas")
        e.networks.await { !it.single().oper }
        ircd.intercept = { s, line -> line.startsWith("OPER ").also { if (it) s.num("491", ":You must wait 6.995s before issuing OPER again") } }
        e.requestOper("pruebas")
        val text = console(e) { it.any { t -> t.startsWith(ChatEngine.OPER_DENIED) } }.single { it.startsWith(ChatEngine.OPER_DENIED) }
        assertEquals(
            "El servidor no te ha dado el estado de operador (You must wait 6.995s before issuing OPER again). " +
                "Con estos mismos datos te lo ha dado hace un momento: espera un poco y vuelve a pedirlo.",
            text,
        )
        until("el aviso en pantalla") { events.contains(EngineEvent.Message("El servidor no te ha dado el estado de operador.")) }
        assertFalse(e.networks.value.single().oper)

        // Pasado el rato, lo mismo vale…
        ircd.intercept = { _, _ -> false }
        e.requestOper("pruebas")
        e.networks.await { it.single().oper }
        assertEquals(3, opers(ircd).size)

        // …y no ha quedado apuntado como rechazo: al reconectar se vuelve a pedir solo.
        ircd.session().close()
        until("la reconexión") { ircd.accepted.get() == 2 }
        until("el OPER de la reconexión") { opers(ircd).size == 4 }
        e.networks.await { it.single().state == ConnState.CONNECTED && it.single().oper }
    }

    @Test
    fun `a mano - desde las opciones de la red o con oper`() = test {
        val ircd = ircd(tls = false)
        ircd.opers["admin"] = FakeIrcd.Oper(password = "secreto")
        val e = engine()
        connect(e, network(ircd, tls = false).copy(operName = "admin", operPassword = "secreto", operAuto = false))

        // Con «pedirlo al conectar» apagado no se pide solo.
        delay(OPER_DELAY * 4)
        assertTrue(opers(ircd).isEmpty())
        assertTrue(e.networks.value.single().canOper)
        assertFalse(e.networks.value.single().oper)

        e.requestOper("pruebas")
        e.networks.await { it.single().oper }
        assertEquals(listOf("OPER admin secreto"), opers(ircd))
        // Lo pedido a mano se contesta a la vista: en el chat abierto (aquí, la consola) y con un aviso.
        console(e) { it.contains(ChatEngine.OPER_GRANTED) }
        until("el aviso en pantalla") { events.contains(EngineEvent.Message(ChatEngine.OPER_GRANTED)) }

        // Ya siéndolo, /oper no manda nada.
        e.send(STATUS, "/oper")
        console(e) { it.count { t -> t == ChatEngine.OPER_GRANTED } == 2 }
        assertEquals(1, opers(ircd).size)

        e.dropOper("pruebas")
        e.networks.await { !it.single().oper }
        assertTrue(ircd.received.contains("MODE rogelio -o"))
        // Dejarlo a petición del usuario también se le confirma a la vista.
        console(e) { it.contains(ChatEngine.OPER_GONE) }
        until("el aviso de que ya no lo es") { events.contains(EngineEvent.Message(ChatEngine.OPER_GONE)) }
        // Sin serlo, dejarlo no manda nada.
        e.dropOper("pruebas")
        delay(200)
        assertEquals(1, ircd.received.count { it == "MODE rogelio -o" })

        // Con argumentos se manda exactamente lo escrito; y si no vale, no se recuerda como rechazo de lo guardado.
        e.send(STATUS, "/oper nadie clave con espacios")
        val denied = console(e) { it.any { t -> t.startsWith(ChatEngine.OPER_DENIED) } }
        assertEquals("OPER nadie :clave con espacios", opers(ircd).last())
        assertEquals(
            "El servidor no te ha dado el estado de operador (No O-lines for your host). Comprueba el nombre y la contraseña de operador.",
            denied.first { it.startsWith(ChatEngine.OPER_DENIED) },
        )
        assertTrue("La contraseña escrita no se queda en pantalla", denied.none { it.contains("clave con espacios") })
        e.send(STATUS, "/oper")
        e.networks.await { it.single().oper }
        assertEquals("OPER admin secreto", opers(ircd).last())
    }

    @Test
    fun `oper sin datos guardados explica como se usa, y la consola no ensena contrasenas`() = test {
        val ircd = ircd(tls = false)
        val e = engine()
        connect(e, network(ircd, tls = false))
        e.send(STATUS, "/oper")
        console(e) { it.any { t -> t.startsWith("Así se usa: /oper nombre [contraseña]") } }
        assertTrue(opers(ircd).isEmpty())

        // Lo escrito tal cual en la consola se manda entero, pero en pantalla la contraseña no se ve.
        e.send(STATUS, "OPER admin secretísima")
        e.send(STATUS, "pass otra-clave")
        e.send(STATUS, "OPER admin")
        val lines = console(e) { it.contains("→ OPER admin") }
        assertTrue(lines.contains("→ OPER admin ••••"))
        assertTrue(lines.contains("→ pass ••••"))
        assertTrue(lines.none { it.contains("secretísima") || it.contains("otra-clave") })
        until("lo enviado") { opers(ircd).size == 2 }
        assertEquals("OPER admin secretísima", opers(ircd).first())
    }

    // ───────────────────────── iniciar sesión con el certificado ─────────────────────────

    @Test
    fun `inicia sesion en la cuenta con el certificado`() = test {
        val ircd = ircd()
        val e = engine()
        val cert = e.certs.create("Cuenta")
        ircd.certAccounts[cert.fp] = "rogelio_cuenta"
        // Aunque haya contraseña guardada, con el certificado no hace falta.
        connect(e, network(ircd).copy(cert = cert.fp, saslExternal = true, saslAccount = "rogelio_cuenta", saslPassword = "clave"))

        val lines = console(e) { it.any { t -> t.startsWith("Has iniciado sesión") } }
        assertTrue(lines.contains("Has iniciado sesión como rogelio_cuenta con tu certificado."))
        val sasl = ircd.received.filter { it.startsWith("AUTHENTICATE") }
        assertEquals(listOf("AUTHENTICATE EXTERNAL", "AUTHENTICATE +"), sasl)
        assertFalse(e.networks.value.single().certUnknown)
        assertTrue(e.buffer(STATUS).value!!.lines.none { it.kind == LineKind.ERROR })
        assertTrue(events.none { it is EngineEvent.Message })
    }

    @Test
    fun `si la red aun no conoce el certificado, entra con la contrasena y ofrece darlo de alta`() = test {
        val ircd = ircd()
        val e = engine()
        val cert = e.certs.create("Cuenta")
        connect(e, network(ircd).copy(cert = cert.fp, saslExternal = true, saslAccount = "cuenta", saslPassword = "clave"))

        val lines = console(e) { it.any { t -> t.startsWith("Esta red aún no conoce tu certificado") } }
        assertEquals(listOf("AUTHENTICATE EXTERNAL", "AUTHENTICATE +", "AUTHENTICATE PLAIN"), ircd.received.filter { it.startsWith("AUTHENTICATE") }.take(3))
        assertTrue(lines.contains("Has iniciado sesión como cuenta."))
        assertTrue(lines.any { it.endsWith("/msg NickServ CERT ADD ${cert.fp}") })
        // El rechazo del certificado no era el resultado: no se cuenta como un fallo.
        assertTrue(lines.none { it.contains("SASL authentication failed") })
        assertTrue(e.buffer(STATUS).value!!.lines.none { it.kind == LineKind.ERROR })
        assertTrue(events.none { it is EngineEvent.Message })
        assertTrue(e.networks.await { it.single().certUnknown }.single().certUnknown)

        e.enrollCert("pruebas")
        until("el alta en NickServ") { ircd.received.contains("PRIVMSG NickServ :CERT ADD ${cert.fp}") }
        e.networks.await { !it.single().certUnknown }
    }

    @Test
    fun `sin contrasena de repuesto, dice que el servidor no reconoce el certificado`() = test {
        val ircd = ircd()
        val e = engine()
        val cert = e.certs.create("Cuenta")
        connect(e, network(ircd).copy(cert = cert.fp, saslExternal = true))

        val text = "El servidor no ha reconocido tu certificado para iniciar sesión."
        val lines = console(e) { it.any { t -> t.startsWith(text) } }
        assertTrue(lines.contains("$text Para darlo de alta, inicia sesión con tu contraseña y escribe: /msg NickServ CERT ADD ${cert.fp}"))
        until("el aviso en pantalla") { events.contains(EngineEvent.Message(text)) }
        // Se sigue dentro, sin identificar.
        assertEquals(ConnState.CONNECTED, e.networks.value.single().state)
        assertFalse(e.networks.value.single().certUnknown)
    }

    @Test
    fun `si el servidor repite al entrar que no ha habido sesion, se cuenta una sola vez`() = test {
        // UnrealIRCd: tras el «no» (904), al terminar de entrar da el intento por cancelado (906).
        val ircd = ircd().also { it.unreal = true }
        val e = engine()
        val cert = e.certs.create("Cuenta")
        connect(e, network(ircd).copy(cert = cert.fp, saslExternal = true))
        val text = "El servidor no ha reconocido tu certificado para iniciar sesión."
        console(e) { it.any { t -> t.startsWith(text) } }
        assertEquals(
            listOf("SASL authentication failed", "$text Para darlo de alta, inicia sesión con tu contraseña y escribe: /msg NickServ CERT ADD ${cert.fp}", NO_MOTD),
            errorsAfterEntering(e),
        )
    }

    @Test
    fun `una contrasena que no vale tambien se cuenta una sola vez, aunque el servidor lo repita`() = test {
        val ircd = ircd().also {
            it.unreal = true
            it.plainOk = false
        }
        val e = engine()
        connect(e, network(ircd).copy(saslAccount = "cuenta", saslPassword = "mala"))
        val text = "No se ha podido iniciar sesión con la cuenta «cuenta». Revisa el nombre y la contraseña en los datos de la red."
        console(e) { it.contains(text) }
        assertEquals(listOf("SASL authentication failed", text, NO_MOTD), errorsAfterEntering(e))
    }

    @Test
    fun `si la contrasena de repuesto tampoco vale, lo dice de la cuenta`() = test {
        val ircd = ircd().also { it.plainOk = false }
        val e = engine()
        val cert = e.certs.create("Cuenta")
        connect(e, network(ircd).copy(cert = cert.fp, saslExternal = true, saslAccount = "cuenta", saslPassword = "mala"))
        console(e) { it.contains("No se ha podido iniciar sesión con la cuenta «cuenta». Revisa el nombre y la contraseña en los datos de la red.") }
        assertEquals(ConnState.CONNECTED, e.networks.value.single().state)
    }

    @Test
    fun `dice cuando el servidor no admite entrar con certificado`() = test {
        val text = "Este servidor no admite iniciar sesión con certificado"
        // Uno que tiene cuentas, pero solo admite contraseñas: es un fallo de lo que se le ha pedido a la app.
        run {
            val ircd = ircd(sasl = "PLAIN")
            val e = engine()
            val cert = e.certs.create("Cuenta")
            connect(e, network(ircd).copy(cert = cert.fp, saslExternal = true))
            console(e) { it.contains("$text.") }
            assertEquals(LineKind.ERROR, e.buffer(STATUS).value!!.lines.first { it.text == "$text." }.kind)
            until("el aviso en pantalla") { events.contains(EngineEvent.Message("$text.")) }
            assertTrue(ircd.received.none { it.startsWith("AUTHENTICATE") })
            // El certificado se presenta igual: puede servir para otra cosa (ser operador).
            assertEquals(cert.fp, ircd.session().certfp)
            e.shutdown()
            storage = MemoryStorage()
            events.clear()
        }
        // Otro que no tiene cuentas (RogerNet, con UnrealIRCd y sin servicios): ahí el certificado es para otra cosa,
        // y no es ningún error. Se cuenta sin alarma y sin aviso en pantalla cada vez que se entra.
        run {
            val ircd = ircd(sasl = "")
            val e = engine()
            val cert = e.certs.create("Cuenta")
            connect(e, network(ircd).copy(cert = cert.fp, saslExternal = true))
            val quiet = "Esta red no ofrece iniciar sesión al conectar: tu certificado se presenta igualmente, pero no hay cuenta en la que entrar con él."
            console(e) { it.contains(quiet) }
            assertTrue(e.buffer(STATUS).value!!.lines.none { it.kind == LineKind.ERROR })
            assertTrue(events.toString(), events.none { it is EngineEvent.Message })
            assertTrue(ircd.received.none { it.startsWith("AUTHENTICATE") })
            assertEquals(cert.fp, ircd.session().certfp)
            e.shutdown()
            storage = MemoryStorage()
        }
        // Con contraseña guardada, entra con ella y lo cuenta sin alarma.
        val ircd = ircd(sasl = "PLAIN")
        val e = engine()
        val cert = e.certs.create("Cuenta")
        connect(e, network(ircd).copy(cert = cert.fp, saslExternal = true, saslAccount = "cuenta", saslPassword = "clave"))
        console(e) { it.contains("$text: se ha iniciado sesión con la contraseña.") }
        assertTrue(e.buffer(STATUS).value!!.lines.none { it.kind == LineKind.ERROR })
    }

    @Test
    fun `avisa cuando el certificado de la red no se va a usar`() = test {
        // Sin cifrado no hay certificado que presentar.
        val plain = ircd(tls = false)
        val e = engine()
        val cert = e.certs.create("Operador")
        connect(e, network(plain, tls = false).copy(cert = cert.fp))
        console(e) { it.contains("Esta red tiene un certificado, pero solo se presenta en conexiones cifradas: activa el cifrado en los datos de la red.") }
        e.shutdown()
        storage = MemoryStorage()

        // Y si el certificado ya no está guardado, se conecta sin él y se dice.
        val secure = ircd()
        val other = engine()
        connect(other, network(secure).copy(cert = "ab".repeat(32)))
        console(other) { it.contains("El certificado de esta red no se puede usar (ya no está guardado o su clave no se puede abrir): se conecta sin él.") }
        assertNull(secure.session().certfp)
    }

    @Test
    fun `borrar un certificado lo quita de las redes que lo tenian`() = test {
        val ircd = ircd()
        val e = engine()
        val cert = e.certs.create("Operador")
        val other = e.certs.create("Otro")
        connect(e, network(ircd).copy(cert = cert.fp, saslExternal = true, operName = "Rogelio", operAuto = false))
        e.removeCert(cert.fp)
        val net = e.config.await { it.networks.single().cert.isEmpty() }.networks.single()
        assertFalse(net.saslExternal)
        assertEquals("Rogelio", net.operName)
        assertEquals(listOf(other.fp), e.certs.certs.value.map { it.fp })
        assertFalse(awaitFile(ChatEngine.CONFIG) { !it.contains(cert.fp) }.contains(cert.fp))
        // La conexión abierta sigue como estaba.
        assertEquals(ConnState.CONNECTED, e.networks.value.single().state)
        assertEquals(1, ircd.accepted.get())
    }

    @Test
    fun `cambiar el certificado de una red conectada reconecta con el nuevo`() = test {
        val ircd = ircd()
        val e = engine()
        val first = e.certs.create("Uno")
        val second = e.certs.create("Dos")
        val net = network(ircd).copy(cert = first.fp)
        connect(e, net)
        assertEquals(first.fp, ircd.session().certfp)
        e.saveNetwork(net.copy(cert = second.fp))
        until("la reconexión") { ircd.accepted.get() == 2 && ircd.sessions.lastOrNull()?.welcomed == true }
        assertEquals(second.fp, ircd.session().certfp)
    }

    // ───────────────────────── contraseñas en disco ─────────────────────────

    @Test
    fun `las contrasenas de las redes van cifradas en disco y no se pierden si un dia no se abren`() = test {
        val ircd = ircd(tls = false)
        val box = FakeBox()
        val secrets = listOf("de-servidor", "de-cuenta", "de-operador")
        val net = network(ircd, tls = false).copy(password = "de-servidor", saslAccount = "cuenta", saslPassword = "de-cuenta", operName = "admin", operPassword = "de-operador", operAuto = false)
        val e = engine(box)
        connect(e, net)

        fun sealedCount(text: String) = Regex(Regex.escape(Secrets.PREFIX)).findAll(text).count()
        val file = awaitFile(ChatEngine.CONFIG) { it.contains("onboarded\":true") }
        assertTrue(secrets.none { file.contains(it) })
        assertEquals(3, sealedCount(file))
        // En memoria y hacia el servidor van como son.
        assertEquals(net, e.config.value.networks.single())
        assertTrue(ircd.received.contains("PASS de-servidor"))

        // Guardar otra cosa no vuelve a cifrar lo que ya lo estaba.
        val sealedBefore = box.sealed
        e.updateSettings { it.copy(quitMessage = "Adiós") }
        val after = awaitFile(ChatEngine.CONFIG) { it.contains("Adiós") }
        assertEquals(sealedBefore, box.sealed)
        assertEquals(file.substringAfter("\"networks\""), after.substringAfter("\"networks\""))
        e.shutdown()

        // Al abrir la app otro día, ahí están.
        val again = engine(box)
        again.start()
        again.loaded.await { it }
        assertEquals(net, again.config.value.networks.single())
        again.shutdown()

        // Un día el almacén de claves del teléfono no responde: no hay contraseñas, se avisa, y en disco sigue lo que había.
        val bad = engine(FakeBox(broken = true))
        bad.start()
        bad.loaded.await { it }
        val seen = bad.config.value.networks.single()
        assertEquals(listOf("", "", ""), listOf(seen.password, seen.saslPassword, seen.operPassword))
        assertEquals("cuenta", seen.saslAccount)
        texts(bad.buffer(STATUS).await { s -> texts(s).any { it.startsWith("Alguna contraseña guardada de esta red no se puede leer") } })
        bad.updateSettings { it.copy(quitMessage = "Hasta luego") }
        assertEquals(3, sealedCount(awaitFile(ChatEngine.CONFIG) { it.contains("Hasta luego") }))
        bad.shutdown()

        val good = engine(box)
        good.start()
        good.loaded.await { it }
        assertEquals(net, good.config.value.networks.single())
        good.shutdown()

        // Si en ese estado se guarda la red a mano, vale lo que se haya escrito (y lo ilegible ya no se arrastra).
        val edited = engine(FakeBox(broken = true))
        edited.start()
        edited.loaded.await { it }
        edited.saveNetwork(edited.config.value.networks.single().copy(saslPassword = "nueva"))
        val rewritten = awaitFile(ChatEngine.CONFIG) { it.contains("nueva") }
        assertEquals(0, sealedCount(rewritten))
    }

    @Test
    fun `lo guardado por una version anterior se sigue leyendo y se cifra al guardar`() = test {
        val ircd = ircd(tls = false)
        storage.files[ChatEngine.CONFIG] =
            """{"settings":{"nick":"rogelio"},"networks":[{"id":"pruebas","name":"Pruebas","host":"127.0.0.1","port":${ircd.port},"tls":false,"saslAccount":"cuenta","saslPassword":"de-antes"}],"onboarded":true}"""
        val box = FakeBox()
        val e = engine(box)
        e.start()
        e.loaded.await { it }
        val net = e.config.value.networks.single()
        assertEquals("de-antes", net.saslPassword)
        // Lo nuevo viene apagado: ni certificado ni operador.
        assertEquals(listOf("", "", ""), listOf(net.cert, net.operName, net.operPassword))
        assertFalse(net.saslExternal)
        e.networks.await { it.single().state == ConnState.CONNECTED }
        e.updateSettings { it.copy(quitMessage = "Adiós") }
        val file = awaitFile(ChatEngine.CONFIG) { it.contains("Adiós") }
        assertFalse(file.contains("de-antes"))
        assertTrue(file.contains(Secrets.PREFIX))
    }

    private companion object {
        val STATUS = BufferId.status("pruebas")
        const val OPER_DELAY = 150L

        /** Lo que el servidor de pruebas dice en vez del mensaje del día (un 422, que la consola enseña como error). */
        const val NO_MOTD = "No hay mensaje del día"
    }
}
