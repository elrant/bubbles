package team.elrant.bubbles.xmpp

import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.jivesoftware.smack.AbstractXMPPConnection
import org.jivesoftware.smack.SmackException
import org.jivesoftware.smack.XMPPException
import org.jivesoftware.smack.tcp.XMPPTCPConnectionConfiguration
import org.jivesoftware.smack.util.stringencoder.Base64
import org.jivesoftware.smackx.ping.PingManager
import org.jxmpp.jid.BareJid
import org.jxmpp.jid.impl.JidCreate
import org.slf4j.LoggerFactory
import team.elrant.bubbles.model.ChatMessage
import team.elrant.bubbles.model.Contact
import team.elrant.bubbles.model.OmemoIdentity
import team.elrant.bubbles.model.SignedInAccount
import team.elrant.bubbles.model.Status
import team.elrant.bubbles.store.AccountDatabase
import team.elrant.bubbles.store.AccountLock
import team.elrant.bubbles.store.Database
import team.elrant.bubbles.store.OmemoVault
import team.elrant.bubbles.store.deviceResource
import java.io.IOException
import java.security.Security
import java.time.ZoneOffset
import java.util.Date

/**
 * The app's signed-in XMPP account: connection, roster, presence and messaging.
 *
 * Nothing happens on the network until [initializeConnection]. Callbacks are invoked on Smack
 * threads.
 *
 * @property username localpart of the account's JID.
 * @param password account password; used only for login.
 * @property serviceName XMPP domain; also resolved as the host to connect to.
 * @param onMessage invoked for every incoming chat message that has a body, with this connection as
 *   `source` and the message as it arrived (encryption, stanza id and whether it asks for read receipts). This
 *   includes messages that other devices of ours received (message carbons).
 * @param onRead invoked when `contact` reports having seen our message with stanza id `id` (chat markers).
 * @param onReadElsewhere invoked when another device of ours has read the conversation with `contact` up to their
 *   message with stanza id `id`.
 * @param onSynced invoked with messages that belong to the conversation with `contact` but didn't come in live,
 *   namely ones we sent from another device (message carbons).
 * @param onRosterChanged invoked with this connection when roster entries or contact presences change.
 * @param requireApproval whether OMEMO devices not seen before must be approved instead of trusted on first use;
 *   read whenever a device turns up.
 * @param onReconnected invoked after a dropped connection came back as a new session, so messages may have been missed.
 */
class ConnectedUser(
    val username: String,
    private val password: String,
    val serviceName: String,
    private val onMessage: (source: ConnectedUser, from: BareJid, message: ChatMessage) -> Unit = { _, _, _ ->
    },
    private val onRead: (source: ConnectedUser, contact: BareJid, id: String) -> Unit = { _, _, _ ->
    },
    private val onReadElsewhere: (source: ConnectedUser, contact: BareJid, id: String) -> Unit = { _, _, _ ->
    },
    private val onSynced: (source: ConnectedUser, contact: BareJid, messages: List<ChatMessage>) -> Unit =
        { _, _, _ ->
        },
    private val onRosterChanged: (source: ConnectedUser) -> Unit = {},
    private val requireApproval: () -> Boolean = { false },
    private val onReconnected: (source: ConnectedUser) -> Unit = {},
) {
    /** Active Smack transport, assigned before login so a failed attempt can also be closed. */
    private var connection: AbstractXMPPConnection? = null

    /** Loads contacts and reports roster changes from this account. */
    private val contactRoster = ContactRoster { onRosterChanged(this) }

    /** Uses the current transport and the same roster as contact snapshots. */
    private val presence = UserPresence({ connection }, contactRoster)

    /** Looks up avatar photos for this account and its contacts. */
    private val avatars = VCardAvatars { jid }

    /**
     * When this connection was about to log in. History pulled from the archive stops here: everything later reached
     * us live (or as a carbon copy), so fetching it again would only duplicate messages we sent ourselves, which
     * carry no id to recognise them by.
     */
    private var connectedAt = Date()

    /** Read receipts, both ways. */
    val readReceipts = ReadReceipts(
        own = { jid },
        connection = { connection },
        onRead = { contact, id -> onRead(this, contact, id) },
    )

    /** Transport and storage providers, replaceable before sign-in by in-process tests. */
    internal var connectionSetup = ConnectionSetup(::ClientConnection, AccountLock(address), AccountDatabase::open)

    /** The lock for the active sign-in, kept even if the transport fails to connect. */
    private var lock: AccountLock? = null

    /** Restores the connection after a drop; `null` before sign-in has succeeded. */
    private var reconnect: Reconnect? = null

    /** Routes copies of messages sent or received by other devices on this account. */
    private val carbons = CarbonSync(
        onReceived = { from, message -> onMessage(this, from, message) },
        onSent = { to, message -> onSynced(this, to, listOf(message)) },
        onContactRead = { contact, id -> onRead(this, contact, id) },
        onReadElsewhere = { contact, id -> onReadElsewhere(this, contact, id) },
    )

    /** Owns the key store and delivers the account's decrypted messages. */
    private val omemo = OmemoEncryption(
        own = { jid },
        requireApproval = requireApproval,
        onMessage = { from, message -> onMessage(this, from, message) },
        carbons = carbons,
    )

    /** Sends direct messages and reports incoming plain chat. */
    private val chat = ChatMessages(
        connection = { connection },
        omemo = omemo,
        onMessage = { from, message -> onMessage(this, from, message) },
    )

    /** The server-side message archive from before this connection was made; `null` before [initializeConnection]. */
    val archive: MessageArchive? get() = connection?.let { MessageArchive(it, jid, connectedAt) }

    /** The account's bare JID, `username@serviceName`. */
    val address: String get() = "$username@$serviceName"

    /** [address] as a JID. */
    val jid: BareJid get() = JidCreate.bareFrom(address)

    /** Public account details, with a distinct instance for each sign-in. */
    val account: SignedInAccount by lazy { SignedInAccount(username, jid) }

    /**
     * Connects, logs in, sets up the chat manager and populates the roster. Blocking.
     *
     * First takes the account's [AccountLock], so only one Bubbles instance can be signed in as it at a time.
     *
     * The server is found through the domain's SRV records, direct TLS (XEP-0368) before STARTTLS, and the
     * endpoints are tried in order until one connects; only then is the password sent, once. TLS 1.3 is the only
     * version used, and the certificate must be for [serviceName] ([verifyCertHostname]). Throws if no endpoint
     * connects or the login fails.
     *
     * Once logged in, a connection that drops is reconnected to the same endpoint until [disconnect]; see [Reconnect].
     */
    fun initializeConnection() {
        val setup = connectionSetup
        setup.accountLock.acquire()
        lock = setup.accountLock
        logger.info("logging in {}...", serviceName)
        val service = serviceName
        val conn = connectToFirstEndpoint(setup, service)
        connectedAt = Date()
        conn.login()
        logger.info("...welcome, {}!", username)
        keepConnected(conn, setup.reconnectDelayMillis)

        chat.listen(conn)
        carbons.enable(conn)
        readReceipts.listen(conn)
        contactRoster.load(conn)
        avatars.bind(conn)
        omemo.initialize(conn, address, setup.openDatabase, setup.legacyVault)
    }

    /** Reconnects [conn] after a drop, and pings the server so that a silently dead link counts as one. */
    private fun keepConnected(conn: AbstractXMPPConnection, delayMillis: (Int) -> Long) {
        reconnect = Reconnect(delayMillis) { restoreSession(conn) }.apply { watch(conn) }
        PingManager.getInstanceFor(conn).apply {
            pingInterval = PING_INTERVAL_SECONDS
            registerPingFailedListener { (conn as? ClientConnection)?.drop() }
        }
    }

    /** Sets up what a new session on [conn] has lost; the roster reloads by itself. */
    private fun restoreSession(conn: AbstractXMPPConnection) {
        connectedAt = Date()
        carbons.request(conn)
        try {
            presence.restore()
        } catch (e: SmackException) {
            logger.warn("Could not restore the presence: {}", e.message)
        }
        onReconnected(this)
    }

    /**
     * Connects to the first of [service]'s endpoints that accepts the connection, with TLS established and the
     * certificate checked, and returns that connection. Failed attempts are closed. Throws an [IOException] listing
     * every failure if none works. Does not log in: a rejected password must not be sent on to the next endpoint.
     */
    private fun connectToFirstEndpoint(setup: ConnectionSetup, service: String): AbstractXMPPConnection {
        val failures = mutableListOf<String>()
        var last: Exception? = null
        for (endpoint in setup.findEndpoints(service)) {
            val candidate = setup.createConnection(configurationFor(endpoint, service))
            connection = candidate
            logger.info("connecting to {}:{} ({})", endpoint.host, endpoint.port, endpoint.tlsMode)
            val failure = try {
                return candidate.connect()
            } catch (e: IOException) {
                e
            } catch (e: SmackException) {
                e
            } catch (e: XMPPException) {
                e
            }
            last = failure
            failures += "${endpoint.host}:${endpoint.port} (${endpoint.tlsMode}): ${failure.message}"
            candidate.disconnect()
        }
        throw IOException("Could not connect to $service: ${failures.joinToString("; ")}", last)
    }

    /** The settings for signing in to [service] at [endpoint]; see [clientConfiguration]. */
    private fun configurationFor(endpoint: XmppEndpoint, service: String) =
        clientConfiguration(username, password, service, endpoint, resource = connectionSetup.resource())

    /** Snapshot of the roster with each contact's current presence; empty before [initializeConnection]. */
    fun contacts(): List<Contact> = contactRoster.contacts()

    /**
     * Broadcasts our presence. Blocking. [Status.Offline] is sent as plain available, since it
     * isn't selectable.
     *
     * @param status presence to broadcast.
     * @param personalMessage presence status text; blank sends none.
     */
    fun setPresence(status: Status, personalMessage: String) = presence.setPresence(status, personalMessage)

    /**
     * Replaces the roster groups of [contact] with [groups] (empty: no group), keeping its nickname. Blocking.
     * Does nothing if [contact] isn't in the roster or before [initializeConnection]. Throws if the request fails.
     */
    fun setGroups(contact: BareJid, groups: List<String>) = contactRoster.setGroups(contact, groups)

    /**
     * Sends [message] to [contact] (user@service.name). Blocking. Failures are logged, not thrown.
     *
     * With [encrypt], the message is OMEMO-encrypted if OMEMO is running and [contact] supports it; otherwise it is
     * sent as plain text, which the result reports along with the stanza id it went out under.
     */
    fun sendMessage(contact: BareJid, message: String, encrypt: Boolean) = chat.sendMessage(contact, message, encrypt)

    /**
     * The UTC offset of [contact]'s clock (XEP-0202), asked of their most available device; `null` if they are offline
     * or the request fails. Blocking.
     */
    fun localOffset(contact: BareJid): ZoneOffset? = presence.localOffset(contact)

    /**
     * Our own OMEMO device and its fingerprint; `null` if OMEMO isn't running. Blocking. Throws if the keys can't be
     * read.
     */
    fun ownIdentity(): OmemoIdentity? = omemo.ownIdentity()

    /**
     * The OMEMO devices of [contact] (or of another of our own devices if it is [jid]) with their fingerprints and
     * trust. Empty if OMEMO isn't running. Blocking, and contacts' bundles are fetched. Throws if that fails.
     */
    fun identities(contact: BareJid): List<OmemoIdentity> = omemo.identities(contact)

    /** Trusts or distrusts [identity] from now on. Does nothing if OMEMO isn't running. */
    fun setTrusted(identity: OmemoIdentity, trusted: Boolean) = omemo.setTrusted(identity, trusted)

    /**
     * The vCard (XEP-0054) photo of [contact], or of our own account if it is [jid]; `null` if they
     * have no vCard or no photo, or before [initializeConnection]. Blocking. Throws if the request fails.
     */
    fun avatar(contact: BareJid): ByteArray? = avatars.avatar(contact)

    /** Closes the connection. Blocking. */
    fun disconnect() {
        reconnect?.stop()
        connection?.disconnect()
        omemo.closeStore()
        lock?.release()
        lock = null
    }

    /** Installs the shared Smack providers and checks TLS certificates. */
    companion object {
        /** How long the server may be silent before we ping it. */
        private const val PING_INTERVAL_SECONDS = 60

        /** Reports sign-in progress and certificate failures. */
        private val logger = LoggerFactory.getLogger(ConnectedUser::class.java)

        // Smack's SASL login needs a Base64 encoder, normally registered by smack-java11, which isn't a
        // dependency; back it with the JDK's.
        init {
            // OMEMO's AES/GCM cipher needs a provider that accepts an IvParameterSpec, which the JDK's doesn't.
            Security.insertProviderAt(BouncyCastleProvider(), 1)
            Base64.setEncoder(object : Base64.Encoder {
                /** Uses the JDK encoder for SASL payloads. */
                private val encoder = java.util.Base64.getEncoder()

                /** Uses the JDK decoder for SASL challenges. */
                private val decoder = java.util.Base64.getDecoder()

                /** Decodes a challenge supplied by the server. */
                override fun decode(string: String): ByteArray = decoder.decode(string)

                /** Writes a SASL payload as text. */
                override fun encodeToString(input: ByteArray): String = encoder.encodeToString(input)

                /** Writes text for mechanisms that omit padding. */
                override fun encodeToStringWithoutPadding(input: ByteArray): String = encoder.encodeToString(input)

                /** Writes the encoded payload as bytes. */
                override fun encode(input: ByteArray): ByteArray = encoder.encode(input)
            })
        }
    }
}

/**
 * The resources needed to sign in an account.
 *
 * @property createConnection builds the transport from the account's real connection settings.
 * @property accountLock excludes other instances from using the same account.
 * @property openDatabase opens the unlocked account database.
 * @property legacyVault overrides the location of the legacy key store.
 * @property findEndpoints the places to connect to for an XMPP domain, best first.
 * @property resource the resource this device binds.
 * @property reconnectDelayMillis the wait before each reconnect attempt, counted from 0.
 */
internal class ConnectionSetup(
    val createConnection: (XMPPTCPConnectionConfiguration) -> AbstractXMPPConnection,
    val accountLock: AccountLock,
    val openDatabase: (String) -> Database,
    val legacyVault: OmemoVault? = null,
    val findEndpoints: (String) -> List<XmppEndpoint> = XmppEndpoints.system()::discover,
    val resource: () -> String = ::deviceResource,
    val reconnectDelayMillis: (Int) -> Long = ::backoffMillis,
)
