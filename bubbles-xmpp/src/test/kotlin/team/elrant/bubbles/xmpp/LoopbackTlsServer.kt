package team.elrant.bubbles.xmpp

import java.io.IOException
import java.net.InetAddress
import java.nio.file.Path
import java.security.KeyStore
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.ExtendedSSLSession
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import kotlin.io.path.div
import kotlin.io.path.inputStream

/**
 * What a [LoopbackTlsServer] saw of one connection.
 *
 * @property handshakeFailure why the handshake failed, or `null` if it completed.
 * @property protocol the TLS version agreed.
 * @property serverNames the SNI names the client sent.
 * @property offeredAlpn the ALPN protocols the client offered.
 * @property received the text the client sent after the handshake; empty if nothing arrived.
 * @property readFailure why reading from the client failed, e.g. it closed the connection first.
 */
internal data class Observed(
    val handshakeFailure: IOException?,
    val protocol: String?,
    val serverNames: List<String>,
    val offeredAlpn: List<String>,
    val received: String,
    val readFailure: IOException? = null,
)

/**
 * A TLS server on the loopback interface with a self-signed certificate made by the JDK's `keytool`, for exactly one
 * connection. [trust] is a context that accepts that certificate.
 *
 * @param directory where the key store is written.
 * @param dnsName the DNS name in the certificate's alternative names, or `null` for a certificate with only a
 *   common name of [commonName].
 * @param commonName the subject's common name.
 * @param protocols the TLS versions the server offers.
 */
internal class LoopbackTlsServer(
    directory: Path,
    dnsName: String?,
    commonName: String = dnsName ?: "unnamed.test",
    protocols: Array<String> = arrayOf("TLSv1.3", "TLSv1.2"),
) : AutoCloseable {
    /** Accepts connections from this machine only. */
    private val socket: SSLServerSocket

    /** A context that trusts the server's certificate and nothing else. */
    val trust: SSLContext

    /** The port to connect to. */
    val port: Int get() = socket.localPort

    /** What the server saw, available after the client is done. */
    val observed: CompletableFuture<Observed> = CompletableFuture()

    init {
        val store = directory / "server-$commonName.p12"
        val command = mutableListOf(
            keytool(), "-genkeypair", "-alias", "server", "-keyalg", "EC", "-groupname", "secp256r1",
            "-dname", "CN=$commonName", "-validity", "2", "-keystore", store.toString(), "-storetype", "PKCS12",
            "-storepass", PASSWORD, "-keypass", PASSWORD,
        )
        if (dnsName != null) command += listOf("-ext", "san=dns:$dnsName")
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0) { "keytool failed: $output" }

        val keys = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, PASSWORD.toCharArray()) } }
        val keyManagers = KeyManagerFactory.getInstance("SunX509").apply { init(keys, PASSWORD.toCharArray()) }
        val trustManagers = TrustManagerFactory.getInstance("PKIX").apply { init(keys) }
        trust = SSLContext.getInstance("TLS").apply { init(null, trustManagers.trustManagers, null) }
        val serverContext = SSLContext.getInstance("TLS").apply { init(keyManagers.keyManagers, null, null) }
        socket = serverContext.serverSocketFactory.createServerSocket(0, 1, InetAddress.getLoopbackAddress())
            as SSLServerSocket
        socket.enabledProtocols = protocols
        Thread({ serve() }, "loopback-tls-server").apply { isDaemon = true }.start()
    }

    /** Accepts one connection, completes the handshake if the client lets it, and records what happened. */
    private fun serve() {
        val offered = mutableListOf<String>()
        try {
            val client = socket.accept() as SSLSocket
            client.use {
                it.handshakeApplicationProtocolSelector = java.util.function.BiFunction { _, offer ->
                    offered += offer
                    offer.firstOrNull()
                }
                it.soTimeout = READ_TIMEOUT_MILLIS
                try {
                    it.startHandshake()
                } catch (e: IOException) {
                    observed.complete(Observed(e, null, emptyList(), offered, ""))
                    return
                }
                val names = (it.session as? ExtendedSSLSession)?.requestedServerNames.orEmpty()
                    .filterIsInstance<SNIHostName>()
                    .map { name -> name.asciiName }
                var received = ""
                var readFailure: IOException? = null
                try {
                    val buffer = ByteArray(BUFFER_SIZE)
                    val count = it.inputStream.read(buffer)
                    if (count > 0) received = String(buffer, 0, count)
                } catch (e: IOException) {
                    // The client closed the connection without sending anything, which is what the tests look for.
                    readFailure = e
                }
                observed.complete(Observed(null, it.session.protocol, names, offered, received, readFailure))
            }
        } catch (e: IOException) {
            observed.completeExceptionally(e)
        }
    }

    /** Stops listening. */
    override fun close() = socket.close()

    private companion object {
        /** Every test certificate's key store password. */
        const val PASSWORD = "changeit"

        /** How long the server waits for the client to speak before it records that nothing came. */
        const val READ_TIMEOUT_MILLIS = 2_000

        /** Room for the short messages the tests send. */
        const val BUFFER_SIZE = 256

        /** The `keytool` of the JVM running the tests; the test fails loudly if it is missing. */
        fun keytool(): String {
            val tool = Path.of(System.getProperty("java.home"), "bin", "keytool")
            check(tool.toFile().canExecute()) { "keytool not found at $tool; the TLS tests need the JDK's keytool" }
            return tool.toString()
        }
    }
}
