package team.elrant.bubbles.xmpp

import org.jivesoftware.smack.SmackException
import org.jivesoftware.smack.XMPPConnection
import org.jivesoftware.smack.XMPPException
import org.jivesoftware.smack.packet.Message
import org.jivesoftware.smack.packet.Stanza
import org.jivesoftware.smackx.carbons.packet.CarbonExtension
import org.jivesoftware.smackx.omemo.OmemoManager
import org.jivesoftware.smackx.omemo.OmemoMessage
import org.jivesoftware.smackx.omemo.exceptions.CorruptedOmemoKeyException
import org.jivesoftware.smackx.omemo.internal.OmemoDevice
import org.jivesoftware.smackx.omemo.listener.OmemoMessageListener
import org.jivesoftware.smackx.omemo.signal.SignalOmemoService
import org.jivesoftware.smackx.omemo.trust.OmemoFingerprint
import org.jivesoftware.smackx.omemo.trust.TrustState
import org.jivesoftware.smackx.pubsub.PubSubException
import org.jxmpp.jid.BareJid
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import team.elrant.bubbles.model.ChatMessage
import team.elrant.bubbles.model.OmemoIdentity
import team.elrant.bubbles.store.Database
import team.elrant.bubbles.store.OmemoVault
import java.io.IOException

/**
 * Owns the OMEMO key store and handles encrypted messages and device trust for one account.
 *
 * @param own the account's JID for reporting its device identity.
 * @param requireApproval whether newly seen devices require explicit approval.
 * @param onMessage delivers decrypted incoming chat messages.
 * @param carbons routes decrypted copies of other devices' messages.
 */
internal class OmemoEncryption(
    private val own: () -> BareJid,
    private val requireApproval: () -> Boolean,
    private val onMessage: (from: BareJid, message: ChatMessage) -> Unit,
    private val carbons: CarbonSync,
) {
    /** Assigned only after the device and bundle have been published. */
    private var omemo: OmemoManager? = null

    /** Stores trust decisions used by Smack and the device list UI. */
    private var trust: DeviceTrust? = null

    /** Kept open while Smack can use the account's key store. */
    private var database: Database? = null

    /** Enables OMEMO for the logged-in transport. A startup failure leaves plain chat available. */
    fun initialize(
        conn: XMPPConnection,
        address: String,
        openDatabase: (String) -> Database,
        legacyVault: OmemoVault?,
    ) {
        omemo = start(conn, address, openDatabase, legacyVault)
        if (omemo == null) closeStore()
    }

    /**
     * Starts OMEMO on [conn]: opens the key store, publishes our device and bundle, and routes decrypted messages to
     * `onMessage`. Returns `null` if that fails, in which case messages go out unencrypted; signing in still works.
     */
    private fun start(
        conn: XMPPConnection,
        address: String,
        openDatabase: (String) -> Database,
        legacyVault: OmemoVault?,
    ): OmemoManager? = try {
        val database = openDatabase(address)
        this.database = database
        // Older versions kept the keys in files. With an empty database OMEMO would create a new device, so if they
        // can't be moved over this throws and OMEMO stays off.
        LegacyOmemo.migrate(address, database, legacyVault ?: OmemoVault(address))
        SignalOmemoService.acknowledgeLicense()
        SignalOmemoService.setup()
        (SignalOmemoService.getInstance() as SignalOmemoService).omemoStoreBackend = SqlOmemoStore(database)
        OmemoManager.getInstanceFor(conn).also { manager ->
            val deviceTrust = DeviceTrust(database, requireApproval)
            trust = deviceTrust
            manager.setTrustCallback(deviceTrust)
            manager.addOmemoMessageListener(object : OmemoMessageListener {
                /** Routes a decrypted chat message with its original stanza metadata. */
                override fun onOmemoMessageReceived(stanza: Stanza, decrypted: OmemoMessage.Received) {
                    val body = decrypted.body ?: return
                    val message = stanza as? Message
                    val from = message?.from?.asBareJid() ?: return
                    logger.info("Received encrypted message from {}", from)
                    onMessage(
                        from,
                        ChatMessage(
                            body,
                            outgoing = false,
                            encrypted = true,
                            id = stanza.stanzaId,
                            markable = message.isMarkable(),
                        ),
                    )
                }

                /** Routes encrypted carbon copies through the same handler as plain copies. */
                override fun onOmemoCarbonCopyReceived(
                    direction: CarbonExtension.Direction,
                    carbonCopy: Message,
                    wrappingMessage: Message,
                    decryptedCarbonCopy: OmemoMessage.Received,
                ) {
                    val body = decryptedCarbonCopy.body ?: return
                    carbons.deliver(direction, carbonCopy, body, encrypted = true)
                }
            })
            manager.initialize()
            logger.info("OMEMO ready, device {}", manager.deviceId)
        }
    } catch (e: SmackException) {
        omemoUnavailable("server error", e)
    } catch (e: XMPPException) {
        omemoUnavailable("server refused", e)
    } catch (e: CorruptedOmemoKeyException) {
        omemoUnavailable("stored keys are corrupted", e)
    } catch (e: PubSubException.NotALeafNodeException) {
        omemoUnavailable("the server's PEP node is not a leaf", e)
    } catch (e: IOException) {
        omemoUnavailable("keys can't be stored safely", e)
    }

    /** Logs why OMEMO can't run, for [reason], and returns no manager. */
    private fun omemoUnavailable(reason: String, cause: Exception): OmemoManager? {
        logger.warn("OMEMO unavailable, {}: {}", reason, cause.message)
        return null
    }

    /**
     * Our own OMEMO device and its fingerprint; `null` if OMEMO isn't running. Blocking. Throws if the keys can't be
     * read.
     */
    fun ownIdentity(): OmemoIdentity? {
        val manager = omemo ?: return null
        return OmemoIdentity(
            own(), manager.deviceId, manager.ownFingerprint.toString(), OmemoIdentity.Trust.Trusted,
        )
    }

    /**
     * The devices, fingerprints and trust decisions for [contact], which may be our own account.
     * Empty if OMEMO isn't running. Blocking. Throws if the bundles cannot be fetched.
     */
    fun identities(contact: BareJid): List<OmemoIdentity> {
        val manager = omemo
        val decisions = trust
        if (manager == null || decisions == null) return emptyList()
        return manager.getActiveFingerprints(contact).map { (device, fingerprint) ->
            OmemoIdentity(
                contact, device.deviceId, fingerprint.toString(),
                when (decisions.peek(device, fingerprint)) {
                    TrustState.trusted -> OmemoIdentity.Trust.Trusted
                    TrustState.untrusted -> OmemoIdentity.Trust.Untrusted
                    TrustState.undecided -> OmemoIdentity.Trust.Undecided
                },
            )
        }.sortedBy { it.deviceId }
    }

    /** Trusts or distrusts [identity] from now on. Does nothing if OMEMO isn't running. */
    fun setTrusted(identity: OmemoIdentity, trusted: Boolean) {
        val manager = omemo ?: return
        val device = OmemoDevice(identity.jid, identity.deviceId)
        val fingerprint = OmemoFingerprint(identity.fingerprint)
        if (trusted) {
            manager.trustOmemoIdentity(device, fingerprint)
        } else {
            manager.distrustOmemoIdentity(device, fingerprint)
        }
    }

    /** Encrypts for [contact] when OMEMO is ready and supported there. Throws if encryption fails. */
    fun encryptIfSupported(contact: BareJid, message: String): OmemoMessage.Sent? =
        omemo?.takeIf { it.contactSupportsOmemo(contact) }?.encrypt(contact, message)

    /** Releases the key store after the transport stops, or if setup fails. */
    fun closeStore() {
        database?.close()
        database = null
    }

    /** Keeps setup and incoming encryption diagnostics together. */
    private companion object {
        /** Reports setup failures and decrypted message arrival. */
        val logger: Logger = LoggerFactory.getLogger(OmemoEncryption::class.java)
    }
}
