package es.rogertp.onda.core.net

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/** Una conexión abierta con un servidor: dos flujos de bytes. */
interface Transport : Closeable {
    val input: InputStream
    val output: OutputStream
}

/**
 * Certificado de cliente listo para presentarlo en una conexión cifrada: el servidor reconoce por su huella a
 * quien se conecta (así se identifican los operadores de red, y sirve también para iniciar sesión en la cuenta).
 */
class ClientIdentity(
    /** El certificado y, detrás, los intermedios que lo acompañen. */
    val chain: List<X509Certificate>,
    val key: PrivateKey,
) {
    override fun toString(): String = "ClientIdentity(…)"
}

/** Abre conexiones. Es bloqueante: se llama desde un hilo de entrada/salida. */
fun interface TransportFactory {
    /** [identity] solo cuenta en conexiones cifradas: es el certificado que se presenta si el servidor lo pide. */
    @Throws(IOException::class)
    fun open(host: String, port: Int, tls: Boolean, allowInvalidCert: Boolean, timeoutMs: Int, identity: ClientIdentity?): Transport
}

/** Conexiones reales por TCP, con o sin cifrado TLS. */
object SocketTransports : TransportFactory {
    private class SocketTransport(private val socket: Socket) : Transport {
        override val input: InputStream = socket.getInputStream()
        override val output: OutputStream = socket.getOutputStream()

        override fun close() {
            socket.close()
        }
    }

    /** Solo para servidores con certificado propio, cuando el usuario lo pide expresamente en los ajustes de la red. */
    private val trustAnyone = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private val trustAll: SSLSocketFactory by lazy { factory(null, true) }

    /**
     * Presenta siempre el mismo certificado, sea cual sea la lista de autoridades que diga aceptar el servidor: los
     * certificados de IRC son autofirmados y el servidor solo mira su huella, así que esa lista no dice nada.
     */
    private class FixedKeyManager(private val identity: ClientIdentity) : X509ExtendedKeyManager() {
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String = ALIAS

        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?): String = ALIAS

        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> = arrayOf(ALIAS)

        override fun getCertificateChain(alias: String?): Array<X509Certificate>? = if (alias == ALIAS) identity.chain.toTypedArray() else null

        override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == ALIAS) identity.key else null

        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null

        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

        private companion object {
            const val ALIAS = "onda"
        }
    }

    private fun factory(identity: ClientIdentity?, allowInvalidCert: Boolean): SSLSocketFactory {
        val context = SSLContext.getInstance("TLS")
        // Sin gestor de confianza propio (null) valen las autoridades del sistema, como en cualquier conexión segura.
        context.init(identity?.let { arrayOf(FixedKeyManager(it)) }, if (allowInvalidCert) arrayOf(trustAnyone) else null, SecureRandom())
        return context.socketFactory
    }

    override fun open(host: String, port: Int, tls: Boolean, allowInvalidCert: Boolean, timeoutMs: Int, identity: ClientIdentity?): Transport {
        val plain = connect(host, port, timeoutMs)
        try {
            plain.tcpNoDelay = true
            plain.keepAlive = true
            if (!tls) return SocketTransport(plain)
            val factory = when {
                identity != null -> factory(identity, allowInvalidCert)
                allowInvalidCert -> trustAll
                else -> SSLSocketFactory.getDefault() as SSLSocketFactory
            }
            val secure = factory.createSocket(plain, host, port, true) as SSLSocket
            if (!allowInvalidCert) {
                val params = secure.sslParameters
                params.endpointIdentificationAlgorithm = "HTTPS"
                secure.sslParameters = params
            }
            secure.soTimeout = timeoutMs
            secure.startHandshake()
            secure.soTimeout = 0
            return SocketTransport(secure)
        } catch (e: Throwable) {
            runCatching { plain.close() }
            throw e
        }
    }

    /** Prueba una a una las direcciones del servidor (IPv6 e IPv4): en redes móviles no siempre funcionan las dos. */
    private fun connect(host: String, port: Int, timeoutMs: Int): Socket {
        val addresses = InetAddress.getAllByName(host)
        val each = maxOf(4000, timeoutMs / addresses.size.coerceAtLeast(1))
        var last: IOException? = null
        for (address in addresses) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(address, port), each)
                return socket
            } catch (e: IOException) {
                runCatching { socket.close() }
                last = e
            }
        }
        throw last ?: IOException("sin direcciones para $host")
    }
}
