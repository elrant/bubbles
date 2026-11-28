package team.elrant.bubbles.xmpp

import org.jivesoftware.smack.ConnectionConfiguration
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
            )
            user.initializeConnection()
            assertEquals(listOf("connect", "login"), connection.lifecycle)
            assertEquals("${user.address}/meow", connection.user.toString())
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
        runtimeDirectory = directory.resolve("runtime"),
    )

    /** Uses the normal lock implementation on a test-owned file. */
    private fun lockFor(user: ConnectedUser) = AccountLock(user.address, directory.resolve("account.lock"))
}
