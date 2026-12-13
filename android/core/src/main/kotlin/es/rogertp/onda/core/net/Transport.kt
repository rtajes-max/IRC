package es.rogertp.onda.core.net

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/** Una conexión abierta con un servidor: dos flujos de bytes. */
interface Transport : Closeable {
    val input: InputStream
    val output: OutputStream
}

/** Abre conexiones. Es bloqueante: se llama desde un hilo de entrada/salida. */
fun interface TransportFactory {
    @Throws(IOException::class)
    fun open(host: String, port: Int, tls: Boolean, allowInvalidCert: Boolean, timeoutMs: Int): Transport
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
    private val trustAll: SSLSocketFactory by lazy {
        val manager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(manager), SecureRandom())
        context.socketFactory
    }

    override fun open(host: String, port: Int, tls: Boolean, allowInvalidCert: Boolean, timeoutMs: Int): Transport {
        val plain = connect(host, port, timeoutMs)
        try {
            plain.tcpNoDelay = true
            plain.keepAlive = true
            if (!tls) return SocketTransport(plain)
            val factory = if (allowInvalidCert) trustAll else SSLSocketFactory.getDefault() as SSLSocketFactory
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
