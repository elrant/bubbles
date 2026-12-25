package team.elrant.bubbles.xmpp

import org.jivesoftware.smack.ConnectionConfiguration
import org.jivesoftware.smack.packet.Presence
import org.jivesoftware.smack.tcp.XMPPTCPConnectionConfiguration
import org.jivesoftware.smackx.chat_markers.element.ChatMarkersElements
import org.jivesoftware.smackx.omemo.OmemoManager
import org.jivesoftware.smackx.omemo.element.OmemoElement
import org.jivesoftware.smackx.omemo.element.OmemoElement_VAxolotl
import org.junit.jupiter.api.io.TempDir
import org.jxmpp.jid.BareJid
import org.jxmpp.jid.impl.JidCreate
import team.elrant.bubbles.model.ChatMessage
import team.elrant.bubbles.model.Contact
import team.elrant.bubbles.model.Status
import team.elrant.bubbles.store.AccountLock
import team.elrant.bubbles.store.Database
import team.elrant.bubbles.store.KeyWrap
import team.elrant.bubbles.store.OmemoVault
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Exercises sign-in and message handling with real Smack managers over an in-process transport. */
class ConnectedUserTest {
    /** Isolates account locks and the encrypted database from the user's files. */
    @TempDir
    lateinit var directory: Path

    /** The remote contact is also the second OMEMO device in the round trip. */
    private val contact = JidCreate.entityBareFrom("bub8-test-peer@localhost")

    /** Verifies the connection settings, login order, roster load and presence callbacks. */
    @Test
    fun signInTracksRosterAndPresence() {
        val changes = LinkedBlockingQueue<ConnectedUser>()
        val user = ConnectedUser("bub8-test-user", "test-password", "localhost", onRosterChanged = { source ->
            if (source.contacts().any { it.status == Status.Busy }) changes.add(source)
        })
        val server = InProcessXmppServer(contact)
        lateinit var connection: InProcessXmppConnection

        assertTrue(user.contacts().isEmpty())
        try {
            user.connectionSetup = ConnectionSetup(
                { configuration ->
                    assertEquals(ConnectionConfiguration.SecurityMode.required, configuration.securityMode)
                    assertEquals("localhost", configuration.xmppServiceDomain.toString())
                    InProcessXmppConnection(configuration, server).also { connection = it }
                },
                lockFor(user),
                { throw IOException("OMEMO storage disabled for this roster test") },
                findEndpoints = { listOf(LOCAL_ENDPOINT) },
                resource = { TEST_RESOURCE },
            )
            user.initializeConnection()
            assertEquals(listOf("connect", "login"), connection.lifecycle)
            assertEquals("${user.address}/$TEST_RESOURCE", connection.user.toString())
            assertEquals(listOf(Contact(contact, "Peer", listOf("Friends"), Status.Offline, null)), user.contacts())

            connection.receive(
                "<presence from='$contact/phone'><show>dnd</show><status>In a call</status></presence>",
            )
            assertSame(user, changes.poll(5, TimeUnit.SECONDS))
            assertEquals(
                Contact(contact, "Peer", listOf("Friends"), Status.Busy, "In a call"),
                user.contacts().single(),
            )
        } finally {
            user.disconnect()
        }
        assertFalse(connection.isConnected)
    }

    /** A rejected login escapes to the caller before roster or key setup. */
    @Test
    fun rejectedLoginStopsSetup() {
        val user = ConnectedUser("bub8-test-rejected", "invalid-password", "localhost")
        val server = InProcessXmppServer(contact)
        lateinit var connection: InProcessXmppConnection
        try {
            val failure = assertFailsWith<IOException> {
                user.connectionSetup = ConnectionSetup(
                    { configuration -> InProcessXmppConnection(configuration, server).also { connection = it } },
                    lockFor(user),
                    { error("A failed login must not open the account database") },
                    findEndpoints = { listOf(LOCAL_ENDPOINT) },
                    resource = { TEST_RESOURCE },
                )
                user.initializeConnection()
            }
            assertEquals("Credentials rejected by test transport", failure.message)
            assertEquals(listOf("connect", "login"), connection.lifecycle)
            assertTrue(user.contacts().isEmpty())
        } finally {
            user.disconnect()
        }
        assertFalse(connection.isConnected)
    }

    /** When OMEMO is unavailable, plain sends and receives still carry the original stanza metadata. */
    @Test
    fun plainChatKeepsMetadata() {
        val incoming = LinkedBlockingQueue<Triple<ConnectedUser, BareJid, ChatMessage>>()
        val user = ConnectedUser("bub9-test-plain", "test-password", "localhost", onMessage = { source, from, message ->
            incoming.add(Triple(source, from, message))
        })
        val server = InProcessXmppServer(contact)
        lateinit var connection: InProcessXmppConnection
        try {
            user.connectionSetup = ConnectionSetup(
                { configuration -> InProcessXmppConnection(configuration, server).also { connection = it } },
                lockFor(user),
                { throw IOException("OMEMO storage disabled for this plain chat test") },
                findEndpoints = { listOf(LOCAL_ENDPOINT) },
                resource = { TEST_RESOURCE },
            )
            user.initializeConnection()

            val report = user.sendMessage(contact, "plain outgoing", encrypt = true)
            val sent = assertNotNull(connection.sentMessages.poll(5, TimeUnit.SECONDS))
            assertEquals(SendReport(SendResult.Plain, sent.stanzaId), report)
            assertEquals(contact, sent.to)
            assertEquals("plain outgoing", sent.body)
            assertTrue(sent.isMarkable())

            connection.receive(
                "<message xmlns='jabber:client' from='$contact/phone' type='chat' id='plain-reply'>" +
                    "<body>plain reply</body><markable xmlns='urn:xmpp:chat-markers:0'/></message>",
            )
            val (source, from, received) = assertNotNull(incoming.poll(5, TimeUnit.SECONDS))
            assertSame(user, source)
            assertEquals(contact, from)
            assertEquals("plain reply", received.body)
            assertEquals("plain-reply", received.id)
            assertTrue(received.markable)
            assertFalse(received.encrypted)
            assertFalse(received.outgoing)
        } finally {
            user.disconnect()
        }
    }

    /** Sends to a real peer ratchet and delivers its encrypted reply through Smack's stanza listeners. */
    @Test
    fun omemoRoundTripKeepsMetadata() {
        val incoming = LinkedBlockingQueue<Triple<ConnectedUser, BareJid, ChatMessage>>()
        val user = ConnectedUser("bub8-test-omemo", "test-password", "localhost", onMessage = { source, from, message ->
            incoming.add(Triple(source, from, message))
        })
        val server = InProcessXmppServer(contact)
        val peer = peerConnection(server)
        lateinit var connection: InProcessXmppConnection
        lateinit var database: Database
        try {
            user.connectionSetup = ConnectionSetup(
                { configuration -> InProcessXmppConnection(configuration, server).also { connection = it } },
                lockFor(user),
                { Database.open(directory.resolve("account.db"), KeyWrap.random()).also { database = it } },
                legacyVaultFor(user),
                findEndpoints = { listOf(LOCAL_ENDPOINT) },
                resource = { TEST_RESOURCE },
            )
            user.initializeConnection()
            assertNotNull(user.ownIdentity())
            peer.connect().login()
            val manager = OmemoManager.getInstanceFor(peer).apply {
                requestDeviceListUpdateFor(user.jid)
                setTrustCallback(DeviceTrust(database, requireApproval = { false }))
                initialize()
            }

            val report = user.sendMessage(contact, "encrypted outgoing", encrypt = true)
            val sent = assertNotNull(connection.sentMessages.poll(5, TimeUnit.SECONDS))
            assertEquals(SendResult.Encrypted, report.result)
            assertEquals(sent.stanzaId, report.id)
            assertEquals(contact, sent.to)
            assertTrue(sent.isMarkable())
            assertFalse(sent.toXML().contains("encrypted outgoing"))
            val encrypted = assertNotNull(
                sent.getExtensionElement(OmemoElement.NAME_ENCRYPTED, OmemoElement_VAxolotl.NAMESPACE) as? OmemoElement,
            )
            assertEquals("encrypted outgoing", manager.decrypt(user.jid, encrypted).body)

            val reply = manager.encrypt(user.jid, "encrypted reply").buildMessage(
                peer.stanzaFactory.buildMessageStanza()
                    .from(peer.user)
                    .addExtension(ChatMarkersElements.MarkableExtension.INSTANCE),
                user.jid,
            )
            connection.receive(reply.toXML().toString())
            val (source, from, received) = assertNotNull(incoming.poll(5, TimeUnit.SECONDS))
            assertSame(user, source)
            assertEquals(contact, from)
            assertEquals("encrypted reply", received.body)
            assertEquals(reply.stanzaId, received.id)
            assertTrue(received.encrypted)
            assertTrue(received.markable)
            assertFalse(received.outgoing)
            assertNull(incoming.poll(200, TimeUnit.MILLISECONDS))
        } finally {
            peer.disconnect()
            user.disconnect()
        }
    }

    /** An unreachable endpoint is skipped; direct TLS and STARTTLS each get the settings that suit them. */
    @Test
    fun triesNextEndpointOnFailure() {
        val user = ConnectedUser("bub11-test-failover", "test-password", "example.test")
        val server = InProcessXmppServer(contact)
        val configurations = mutableListOf<XMPPTCPConnectionConfiguration>()
        val attempts = mutableListOf<InProcessXmppConnection>()
        try {
            user.connectionSetup = ConnectionSetup(
                { configuration ->
                    configurations += configuration
                    val failure = IOException("refused").takeIf { configurations.size == 1 }
                    InProcessXmppConnection(configuration, server, failure).also { attempts += it }
                },
                lockFor(user),
                { throw IOException("OMEMO storage disabled for this test") },
                findEndpoints = { listOf(TLS_ENDPOINT, PLAIN_ENDPOINT) },
                resource = { TEST_RESOURCE },
            )
            user.initializeConnection()

            assertEquals(2, configurations.size)
            val (direct, starttls) = configurations
            assertEquals("tls.example.test", direct.host.toString())
            assertEquals(443, direct.port.nativeRepresentation())
            assertEquals(ConnectionConfiguration.SecurityMode.disabled, direct.securityMode)
            assertTrue(direct.socketFactory is DirectTlsSocketFactory)
            assertEquals("plain.example.test", starttls.host.toString())
            assertEquals(5222, starttls.port.nativeRepresentation())
            assertEquals(ConnectionConfiguration.SecurityMode.required, starttls.securityMode)
            assertFalse(starttls.socketFactory is DirectTlsSocketFactory)
            for (configuration in configurations) {
                assertEquals("example.test", configuration.xmppServiceDomain.toString())
                assertEquals(listOf("TLSv1.3"), configuration.enabledSSLProtocols.toList())
            }
            assertEquals(listOf("connect"), attempts[0].lifecycle)
            assertEquals(listOf("connect", "login"), attempts[1].lifecycle)
        } finally {
            user.disconnect()
        }
    }

    /** When no endpoint connects, the error names every endpoint and why it failed. */
    @Test
    fun reportsEveryEndpointThatFailed() {
        val user = ConnectedUser("bub11-test-unreachable", "test-password", "example.test")
        val server = InProcessXmppServer(contact)
        var count = 0
        try {
            user.connectionSetup = ConnectionSetup(
                { configuration -> InProcessXmppConnection(configuration, server, IOException("refused ${++count}")) },
                lockFor(user),
                { throw IOException("OMEMO storage disabled for this test") },
                findEndpoints = { listOf(TLS_ENDPOINT, PLAIN_ENDPOINT) },
                resource = { TEST_RESOURCE },
            )
            val failure = assertFailsWith<IOException> { user.initializeConnection() }
            val message = failure.message.orEmpty()
            assertTrue("tls.example.test:443 (DIRECT): refused 1" in message, message)
            assertTrue("plain.example.test:5222 (STARTTLS): refused 2" in message, message)
        } finally {
            user.disconnect()
        }
    }

    /** A rejected password stops the sign-in; it is not sent to the next endpoint. */
    @Test
    fun passwordGoesToOneEndpointOnly() {
        val user = ConnectedUser("bub11-test-password", "invalid-password", "example.test")
        val server = InProcessXmppServer(contact)
        var created = 0
        try {
            user.connectionSetup = ConnectionSetup(
                { configuration ->
                    created++
                    InProcessXmppConnection(configuration, server)
                },
                lockFor(user),
                { error("A failed login must not open the account database") },
                findEndpoints = { listOf(TLS_ENDPOINT, PLAIN_ENDPOINT) },
                resource = { TEST_RESOURCE },
            )
            assertFailsWith<IOException> { user.initializeConnection() }
            assertEquals(1, created)
        } finally {
            user.disconnect()
        }
    }

    /** A dropped link is retried, and the new session gets our presence back; signing out ends that. */
    @Test
    fun reconnectsAfterDrop() {
        val reconnected = LinkedBlockingQueue<ConnectedUser>()
        val user =
            ConnectedUser("test-reconnect", "test-password", "localhost", onReconnected = { reconnected.add(it) })
        val server = InProcessXmppServer(contact)
        val attempts = LinkedBlockingQueue<Int>()
        lateinit var connection: InProcessXmppConnection
        try {
            user.connectionSetup = ConnectionSetup(
                { configuration -> InProcessXmppConnection(configuration, server).also { connection = it } },
                lockFor(user),
                { throw IOException("OMEMO storage disabled for this test") },
                findEndpoints = { listOf(LOCAL_ENDPOINT) },
                resource = { TEST_RESOURCE },
                reconnectDelayMillis = { attempt ->
                    attempts.add(attempt)
                    // The first attempt finds the network still down.
                    if (attempt > 0) connection.connectFailure = null
                    10L
                },
            )
            user.initializeConnection()
            user.setPresence(Status.Busy, "Working")
            connection.sentPresences.clear()

            connection.connectFailure = IOException("network down")
            connection.drop()

            assertSame(user, reconnected.poll(5, TimeUnit.SECONDS))
            assertEquals(listOf("connect", "login", "connect", "connect", "login"), connection.lifecycle)
            assertEquals(listOf(0, 1), attempts.toList())
            assertEquals("${user.address}/$TEST_RESOURCE", connection.user.toString())
            val restored = connection.sentPresences.last()
            assertEquals(Presence.Mode.dnd, restored.mode)
            assertEquals("Working", restored.status)
        } finally {
            user.disconnect()
        }
        assertFalse(connection.isConnected)
        assertNull(reconnected.poll(200, TimeUnit.MILLISECONDS))
    }

    /** The other OMEMO device signs in through the same fixture's PEP nodes. */
    private fun peerConnection(server: InProcessXmppServer) = InProcessXmppConnection(
        XMPPTCPConnectionConfiguration.builder()
            .setXmppDomain(contact.asDomainBareJid())
            .setUsernameAndPassword(contact.localpart, "test-password")
            .setResource("phone")
            .build(),
        server,
    )

    /** Points migration at an empty test directory so it cannot read the user's key store. */
    private fun legacyVaultFor(user: ConnectedUser) = OmemoVault(
        user.address,
        vaultFile = directory.resolve("legacy.vault"),
        legacyDirectory = directory.resolve("legacy"),
        runtimeDirectoryFor = { directory.resolve("runtime") },
    )

    /** Uses the normal lock implementation on a test-owned file. */
    private fun lockFor(user: ConnectedUser) = AccountLock(user.address, directory.resolve("account.lock"))

    /** Endpoints the tests hand to the connection. */
    private companion object {
        /** The resource the tests sign in with, so that the user's own file is never touched. */
        const val TEST_RESOURCE = "bubbles-0123abcd"

        /** The endpoint the in-process transport pretends to reach. */
        val LOCAL_ENDPOINT = XmppEndpoint("localhost", 5222, TlsMode.STARTTLS)

        /** A direct-TLS endpoint, tried before [PLAIN_ENDPOINT]. */
        val TLS_ENDPOINT = XmppEndpoint("tls.example.test", 443, TlsMode.DIRECT)

        /** A STARTTLS endpoint, tried after [TLS_ENDPOINT]. */
        val PLAIN_ENDPOINT = XmppEndpoint("plain.example.test", 5222, TlsMode.STARTTLS)
    }
}
