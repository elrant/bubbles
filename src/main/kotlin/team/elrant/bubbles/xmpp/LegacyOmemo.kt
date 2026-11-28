package team.elrant.bubbles.xmpp

import com.fasterxml.jackson.annotation.JsonProperty
import org.jivesoftware.smackx.omemo.internal.OmemoDevice
import org.jivesoftware.smackx.omemo.signal.SignalFileBasedOmemoStore
import org.jxmpp.jid.BareJid
import org.jxmpp.jid.impl.JidCreate
import org.jxmpp.stringprep.XmppStringprepException
import org.slf4j.LoggerFactory
import team.elrant.bubbles.store.Database
import team.elrant.bubbles.store.OmemoVault
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.Path

/**
 * Moves the OMEMO state of older versions (the sealed `omemo/<account>.vault`, or the plain `omemo/<account>/` before
 * that) into the account's [Database]. Without this an upgrade would start a new OMEMO device, and every contact
 * would have to trust it again.
 *
 * The old files are read with Smack's own file-based store, so the formats can't drift, and written through
 * [SqlOmemoStore]. The copy is one transaction. Once it has committed, the vault is renamed to `<name>.vault.imported`
 * and can be deleted when everything is seen to work.
 */
internal object LegacyOmemo {
    private val logger = LoggerFactory.getLogger(LegacyOmemo::class.java)
    private val MAPPER = JsonMapper.builder().build()

    /** The directory name Smack's file store gives a device list entry of its own, in case of unrelated entries. */
    private const val STORE_DIRECTORY = "OMEMO_Store"
    private const val CONTACTS_DIRECTORY = "contacts"
    private const val TRUST_FILE = "trust.json"

    /**
     * Imports the older versions' OMEMO state of [account] into [database], if there is any and the database holds no
     * OMEMO device yet. Throws [IOException] if the old state exists but can't be read (keyring locked, bad vault),
     * in which case nothing was changed and OMEMO must not start: with an empty database it would create a new device.
     */
    fun migrate(account: String, database: Database, vault: OmemoVault = OmemoVault(account)) {
        if (!vault.hasLegacyData()) return
        if (database.queryInt("SELECT count(*) FROM omemo_own_device") > 0) {
            logger.warn("The database of {} already has OMEMO keys; setting the older ones aside", account)
        } else {
            val directory = vault.open()
            try {
                importDirectory(directory, database)
            } finally {
                vault.close()
            }
            logger.info("Imported the OMEMO keys of {} into the database", account)
        }
        vault.setAside()
    }

    /**
     * Copies everything in the plain key store under [directory] (and its `trust.json`) into [database], all or
     * nothing: if any part can't be read, nothing is added.
     */
    fun importDirectory(directory: Path, database: Database) {
        val source = SignalFileBasedOmemoStore(directory.toFile())
        val target = SqlOmemoStore(database)
        database.transaction {
            for ((jid, userDirectory) in jidDirectories(File(directory.toFile(), STORE_DIRECTORY))) {
                for (deviceDirectory in deviceDirectories(userDirectory)) {
                    val own = OmemoDevice(jid, deviceDirectory.name.toInt())
                    copyOwnDevice(source, target, own)
                    copyContacts(source, target, own, File(deviceDirectory, CONTACTS_DIRECTORY))
                }
            }
            importTrust(directory.resolve(TRUST_FILE), database)
        }
    }

    private fun copyOwnDevice(source: SignalFileBasedOmemoStore, target: SqlOmemoStore, own: OmemoDevice) {
        source.loadOmemoIdentityKeyPair(own)?.let { target.storeOmemoIdentityKeyPair(own, it) }
        source.loadOmemoPreKeys(own).forEach { (id, key) -> target.storeOmemoPreKey(own, id, key) }
        source.loadOmemoSignedPreKeys(own).forEach { (id, key) -> target.storeOmemoSignedPreKey(own, id, key) }
        source.getDateOfLastSignedPreKeyRenewal(own)?.let { target.setDateOfLastSignedPreKeyRenewal(own, it) }
    }

    private fun copyContacts(source: SignalFileBasedOmemoStore, target: SqlOmemoStore, own: OmemoDevice, dir: File) {
        for ((contact, contactDirectory) in jidDirectories(dir)) {
            target.storeCachedDeviceList(own, contact, source.loadCachedDeviceList(own, contact))
            for (deviceDirectory in deviceDirectories(contactDirectory)) {
                copyPeer(source, target, own, OmemoDevice(contact, deviceDirectory.name.toInt()))
            }
        }
    }

    private fun copyPeer(
        source: SignalFileBasedOmemoStore,
        target: SqlOmemoStore,
        own: OmemoDevice,
        peer: OmemoDevice,
    ) {
        source.loadOmemoIdentityKey(own, peer)?.let { target.storeOmemoIdentityKey(own, peer, it) }
        source.loadRawSession(own, peer)?.let { target.storeRawSession(own, peer, it) }
        target.storeOmemoMessageCounter(own, peer, source.loadOmemoMessageCounter(own, peer))
        source.getDateOfLastReceivedMessage(own, peer)?.let { target.setDateOfLastReceivedMessage(own, peer, it) }
        source.getDateOfLastDeviceIdPublication(own, peer)?.let {
            target.setDateOfLastDeviceIdPublication(own, peer, it)
        }
    }

    /** The trust decisions of the old `trust.json` at [file], if there is one; decisions already stored win. */
    private fun importTrust(file: Path, database: Database) {
        if (!Files.exists(file)) return
        val saved = try {
            MAPPER.readValue(file.toFile(), SavedTrust::class.java).entries.orEmpty()
        } catch (e: JacksonException) {
            throw IOException("Cannot read the old trust decisions $file: ${e.message}", e)
        }
        for ((key, pinned) in saved) {
            val separator = key.lastIndexOf(':')
            val deviceId = key.substring(separator + 1).toIntOrNull()
            val decision = pinned.fingerprint?.let { fingerprint -> pinned.state?.let { fingerprint to it } }
            if (separator < 0 || deviceId == null || decision == null) {
                logger.warn("Skipping the unreadable old trust decision for {}", key)
                continue
            }
            database.update(
                "INSERT OR IGNORE INTO omemo_trust (device_jid, device_id, fingerprint, state) VALUES (?, ?, ?, ?)",
                key.substring(0, separator), deviceId, decision.first, decision.second,
            )
        }
    }

    /** The subdirectories of [parent] named by a URL-encoded JID, with the JID; others are skipped. */
    private fun jidDirectories(parent: File): List<Pair<BareJid, File>> =
        parent.listFiles(File::isDirectory).orEmpty().mapNotNull { directory ->
            try {
                JidCreate.bareFrom(URLDecoder.decode(directory.name, Charsets.UTF_8)) to directory
            } catch (e: XmppStringprepException) {
                logger.warn("Skipping the old OMEMO directory {}: {}", directory.name, e.message)
                null
            }
        }

    /** The subdirectories of [parent] named by a device id. */
    private fun deviceDirectories(parent: File): List<File> =
        parent.listFiles { file -> file.isDirectory && file.name.toIntOrNull() != null }.orEmpty().toList()

    /** On-disk format of `trust.json`. Nullable because Jackson doesn't know Kotlin's defaults. */
    private data class SavedTrust(@param:JsonProperty("entries") val entries: Map<String, SavedPin>?)

    /** One device's pinned fingerprint and [org.jivesoftware.smackx.omemo.trust.TrustState] name. */
    private data class SavedPin(
        @param:JsonProperty("fingerprint") val fingerprint: String?,
        @param:JsonProperty("state") val state: String?,
    )
}
