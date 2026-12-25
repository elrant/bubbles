package team.elrant.bubbles.xmpp

import org.jivesoftware.smack.tcp.XMPPTCPConnection
import org.jivesoftware.smack.tcp.XMPPTCPConnectionConfiguration
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** The only TLS version hru accepts (spec §6.4). */
internal const val TLS_VERSION = "TLSv1.3"

/** The ALPN protocol of a direct-TLS client connection (XEP-0368, rule 8). */
internal const val ALPN_XMPP_CLIENT = "xmpp-client"

/** Matches the certificate to the host name during the handshake, so a mismatch ends it before the client finishes. */
private const val IDENTIFICATION_ALGORITHM = "HTTPS"

/**
 * Makes sockets that speak TLS from the first byte (XEP-0368) and are safe to hand to Smack as they are.
 *
 * Smack would otherwise treat such a socket as plain text. These sockets finish the handshake and check the
 * certificate while connecting, and only then expose streams, so no stream header, user name or password is ever
 * written to a server that failed the check.
 *
 * @param domain the account's XMPP domain: the server name sent in the handshake and what the certificate is for.
 * @param verify decides, after the handshake, whether the certificate is acceptable for [domain].
 * @param tls the factory for the TLS layer; its trust managers decide which certificate authorities count.
 */
internal class DirectTlsSocketFactory(
    private val domain: String,
    private val verify: (String, SSLSession) -> Boolean = ::verifyCertHostname,
    private val tls: SSLSocketFactory = defaultTlsFactory(),
) : SocketFactory() {
    /** An unconnected socket; Smack connects it, which is when TLS starts. */
    override fun createSocket(): Socket = DirectTlsSocket(domain, verify, tls)

    /** A socket connected to [host]:[port] with TLS established. */
    override fun createSocket(host: String, port: Int): Socket =
        createSocket().apply { connect(InetSocketAddress(host, port)) }

    /** A socket connected to [host]:[port] from [localHost]:[localPort] with TLS established. */
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        createSocket().apply {
            bind(InetSocketAddress(localHost, localPort))
            connect(InetSocketAddress(host, port))
        }

    /** A socket connected to [host]:[port] with TLS established. */
    override fun createSocket(host: InetAddress, port: Int): Socket =
        createSocket().apply { connect(InetSocketAddress(host, port)) }

    /** A socket connected to [address]:[port] from [localAddress]:[localPort] with TLS established. */
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        createSocket().apply {
            bind(InetSocketAddress(localAddress, localPort))
            connect(InetSocketAddress(address, port))
        }

    /** The JDK's TLS 1.3 context and trust store. */
    private companion object {
        /** A factory that trusts the JDK's certificate authorities. */
        fun defaultTlsFactory(): SSLSocketFactory =
            SSLContext.getInstance(TLS_VERSION).apply { init(null, null, null) }.socketFactory
    }
}

/**
 * A socket whose [connect] also does the TLS handshake.
 *
 * It is a plain [Socket] that keeps the TCP connection and exposes the streams of a TLS socket layered over it.
 * [connect] throws, and closes the connection, if the handshake fails, if TLS 1.3 is not agreed, or if [verify]
 * rejects the certificate; callers never see the streams of a server that failed.
 *
 * @param domain the account's XMPP domain, sent as the server name and used as the host name to match.
 * @param verify decides, after the handshake, whether the certificate is acceptable for [domain].
 * @param tlsFactory builds the TLS layer.
 */
internal class DirectTlsSocket(
    private val domain: String,
    private val verify: (String, SSLSession) -> Boolean,
    private val tlsFactory: SSLSocketFactory,
) : Socket() {
    /** The TLS layer, once [connect] has succeeded. */
    private var tls: SSLSocket? = null

    /** Connects, then secures the connection; the timeout also bounds the handshake. */
    override fun connect(endpoint: SocketAddress, timeout: Int) {
        super.connect(endpoint, timeout)
        val port = (endpoint as InetSocketAddress).port
        val layer = tlsFactory.createSocket(this, domain, port, false) as SSLSocket
        try {
            layer.sslParameters = layer.sslParameters.apply {
                protocols = arrayOf(TLS_VERSION)
                serverNames = listOf(SNIHostName(domain))
                applicationProtocols = arrayOf(ALPN_XMPP_CLIENT)
                endpointIdentificationAlgorithm = IDENTIFICATION_ALGORITHM
            }
            val previousTimeout = soTimeout
            if (timeout > 0) soTimeout = timeout
            layer.startHandshake()
            soTimeout = previousTimeout
            if (!verify(domain, layer.session)) {
                throw SSLPeerUnverifiedException("The certificate of $domain was refused")
            }
        } catch (e: IOException) {
            closeAfterFailure(layer, e)
            throw e
        }
        tls = layer
    }

    /** Closes [layer] and the connection after [failure], which stays the reason; a second error is attached to it. */
    private fun closeAfterFailure(layer: SSLSocket, failure: IOException) {
        try {
            layer.close()
        } catch (e: IOException) {
            failure.addSuppressed(e)
        } finally {
            super.close()
        }
    }

    /** The stream of the TLS layer; plain until [connect] has succeeded. */
    override fun getInputStream(): InputStream = tls?.inputStream ?: super.getInputStream()

    /** The stream of the TLS layer; plain until [connect] has succeeded. */
    override fun getOutputStream(): OutputStream = tls?.outputStream ?: super.getOutputStream()

    /** Closes the TLS layer, which sends close_notify, and then the connection. */
    override fun close() {
        try {
            tls?.close()
        } finally {
            super.close()
        }
    }
}

/**
 * A connection to a server that either negotiated TLS itself or secured the socket from the start.
 *
 * Smack decides that a link is secure only after its own STARTTLS upgrade, so over a [DirectTlsSocketFactory] socket it
 * would call a TLS 1.3 link insecure.
 *
 * @param configuration the account's connection settings.
 */
internal class ClientConnection(configuration: XMPPTCPConnectionConfiguration) : XMPPTCPConnection(configuration) {
    /** Whether the socket was secured by [DirectTlsSocketFactory] and not by STARTTLS. */
    private val directTls = configuration.socketFactory is DirectTlsSocketFactory

    /** True after STARTTLS, and always over direct TLS. */
    override fun isSecureConnection(): Boolean = directTls || super.isSecureConnection()

    /** Treats the link as broken: closes it as after a network error, which keeps the stream resumable. */
    fun drop() = notifyConnectionError(IOException("The server stopped answering"))
}
