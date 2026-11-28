package team.elrant.bubbles.xmpp

import org.jivesoftware.smack.SmackException
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [ClientConnection] with Smack's real connection class, over real sockets. */
class ClientConnectionTest {
    /** A scratch directory for the test certificate. */
    @TempDir
    lateinit var directory: Path

    /** A connection to [endpoint] for `user@example.test`; direct-TLS sockets trust [server] if it is given. */
    private fun connectionTo(endpoint: XmppEndpoint, server: LoopbackTlsServer? = null) = ClientConnection(
        clientConfiguration("user", "secret", "example.test", endpoint, "resource") { domain ->
            DirectTlsSocketFactory(domain, tls = checkNotNull(server).trust.socketFactory)
        },
    )

    /** A direct-TLS connection reports itself secure at once; a STARTTLS one only after it has upgraded. */
    @Test
    fun secureOnlyOverDirectTls() {
        LoopbackTlsServer(directory, dnsName = "example.test").use { server ->
            assertTrue(connectionTo(XmppEndpoint("127.0.0.1", server.port, TlsMode.DIRECT), server).isSecureConnection)
        }
        assertFalse(connectionTo(XmppEndpoint("127.0.0.1", 5222, TlsMode.STARTTLS)).isSecureConnection)
    }

    /** Smack's own connection opens its XML stream through our socket, so the first bytes the server sees are TLS. */
    @Test
    fun streamHeaderGoesOverTls() {
        LoopbackTlsServer(directory, dnsName = "example.test").use { server ->
            val connection = connectionTo(XmppEndpoint("127.0.0.1", server.port, TlsMode.DIRECT), server)
            // The test server never answers, so Smack gives up waiting for the stream features.
            assertFailsWith<SmackException> { connection.connect() }
            val observed = server.observed.get(10, TimeUnit.SECONDS)
            connection.disconnect()
            assertEquals("TLSv1.3", observed.protocol)
            assertEquals(listOf("example.test"), observed.serverNames)
            assertTrue("<stream:stream" in observed.received, observed.received)
            assertTrue("to='example.test'" in observed.received || "to=\"example.test\"" in observed.received)
        }
    }

    /** A server whose certificate is for another name is never sent a stream header. */
    @Test
    fun noHeaderToTheWrongServer() {
        LoopbackTlsServer(directory, dnsName = "other.test").use { server ->
            val connection = connectionTo(XmppEndpoint("127.0.0.1", server.port, TlsMode.DIRECT), server)
            // Smack reports a failed TLS handshake as a failure to reach the endpoint.
            val failure = assertFailsWith<SmackException> { connection.connect() }
            assertTrue("javax.net.ssl" in failure.message.orEmpty(), failure.message)
            assertEquals("", server.observed.get(10, TimeUnit.SECONDS).received)
            connection.disconnect()
        }
    }
}
