package team.elrant.bubbles.xmpp

import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Direct TLS against a real TLS server on the loopback interface; no byte reaches a server that fails a check. */
class DirectTlsSocketTest {
    /** A scratch directory for the test certificates. */
    @TempDir
    lateinit var directory: Path

    /** A socket for [domain] that trusts [server]'s certificate. */
    private fun socketFor(
        domain: String,
        server: LoopbackTlsServer,
        verify: (String, javax.net.ssl.SSLSession) -> Boolean = ::verifyCertHostname,
    ) = DirectTlsSocketFactory(domain, verify, server.trust.socketFactory).createSocket()

    /** The address of [server]; the connection goes to the loopback address, as it would to an SRV target. */
    private fun address(server: LoopbackTlsServer) = InetSocketAddress("127.0.0.1", server.port)

    /** What [server] saw, once the client is done. */
    private fun seen(server: LoopbackTlsServer) = server.observed.get(10, TimeUnit.SECONDS)

    /** A matching certificate gives TLS 1.3 with the domain as server name and `xmpp-client` as ALPN. */
    @Test
    fun connectsWithTls13SniAndAlpn() {
        LoopbackTlsServer(directory, dnsName = "example.test").use { server ->
            val socket = socketFor("example.test", server)
            socket.connect(address(server), TIMEOUT_MILLIS)
            socket.getOutputStream().apply {
                write("ping".toByteArray())
                flush()
            }
            val observed = seen(server)
            socket.close()
            assertNull(observed.handshakeFailure)
            assertEquals("TLSv1.3", observed.protocol)
            assertEquals(listOf("example.test"), observed.serverNames)
            assertEquals(listOf("xmpp-client"), observed.offeredAlpn)
            assertEquals("ping", observed.received)
        }
    }

    /** A certificate with only a common name still matches, as with the STARTTLS check. */
    @Test
    fun acceptsCommonNameOnlyCert() {
        LoopbackTlsServer(directory, dnsName = null, commonName = "example.test").use { server ->
            val socket = socketFor("example.test", server)
            socket.connect(address(server), TIMEOUT_MILLIS)
            socket.getOutputStream().apply {
                write("ping".toByteArray())
                flush()
            }
            assertEquals("ping", seen(server).received)
            socket.close()
        }
    }

    /** A certificate for another name ends the handshake, and the server receives nothing. */
    @Test
    fun rejectsCertForAnotherName() {
        LoopbackTlsServer(directory, dnsName = "other.test").use { server ->
            val socket = socketFor("example.test", server)
            assertFailsWith<SSLException> { socket.connect(address(server), TIMEOUT_MILLIS) }
            assertEquals("", seen(server).received)
            assertEquals(true, socket.isClosed)
        }
    }

    /**
     * A certificate that passes the handshake's own check but is refused by the project's check fails the connection
     * after the handshake; the stream was never exposed, so the server still receives nothing.
     */
    @Test
    fun refusesAfterHandshakeQuietly() {
        LoopbackTlsServer(directory, dnsName = "example.test").use { server ->
            val socket = socketFor("example.test", server) { _, _ -> false }
            assertFailsWith<SSLPeerUnverifiedException> { socket.connect(address(server), TIMEOUT_MILLIS) }
            val observed = seen(server)
            assertEquals("", observed.received)
            assertEquals(true, socket.isClosed)
        }
    }

    /** A server that offers only TLS 1.2 is not used. */
    @Test
    fun rejectsATls12OnlyServer() {
        LoopbackTlsServer(directory, dnsName = "example.test", protocols = arrayOf("TLSv1.2")).use { server ->
            val socket = socketFor("example.test", server)
            val failure = assertFailsWith<SSLException> { socket.connect(address(server), TIMEOUT_MILLIS) }
            assertNotNull(failure.message)
            assertEquals("", seen(server).received)
        }
    }

    private companion object {
        /** Long enough for a loopback handshake, short enough to fail a hung test. */
        const val TIMEOUT_MILLIS = 10_000
    }
}
