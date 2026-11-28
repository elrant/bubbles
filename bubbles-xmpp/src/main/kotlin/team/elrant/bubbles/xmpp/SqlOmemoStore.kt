package team.elrant.bubbles.xmpp

import org.jivesoftware.smackx.omemo.OmemoStore
import org.jivesoftware.smackx.omemo.internal.OmemoCachedDeviceList
import org.jivesoftware.smackx.omemo.internal.OmemoDevice
import org.jivesoftware.smackx.omemo.signal.SignalOmemoKeyUtil
import org.jxmpp.jid.BareJid
import org.slf4j.LoggerFactory
import org.whispersystems.libsignal.IdentityKey
import org.whispersystems.libsignal.IdentityKeyPair
import org.whispersystems.libsignal.SessionCipher
import org.whispersystems.libsignal.SignalProtocolAddress
import org.whispersystems.libsignal.ecc.ECPublicKey
import org.whispersystems.libsignal.state.PreKeyBundle
import org.whispersystems.libsignal.state.PreKeyRecord
import org.whispersystems.libsignal.state.SessionRecord
import org.whispersystems.libsignal.state.SignedPreKeyRecord
import team.elrant.bubbles.store.Database
import team.elrant.bubbles.store.DatabaseException
import java.io.IOException
import java.util.Date
import java.util.SortedSet
import java.util.TreeMap
import java.util.TreeSet

/** The libsignal flavour of Smack's [OmemoStore]. */
private typealias SignalStore = OmemoStore<
    IdentityKeyPair,
    IdentityKey,
    PreKeyRecord,
    SignedPreKeyRecord,
    SessionRecord,
    SignalProtocolAddress,
    ECPublicKey,
    PreKeyBundle,
    SessionCipher,
    >

/**
 * Smack's OMEMO key store (identity and pre-keys, sessions, device lists, message counters) kept in the account's
 * encrypted [Database], instead of in files. The same semantics as Smack's file-based store: what isn't stored is
 * `null` (a counter is 0, a device list is empty).
 *
 * Each statement commits by itself, and [Database] lets threads take turns. Failures are [IOException]s where Smack's
 * interface allows them; the methods that can't throw log the failure and answer as if there were nothing stored (or,
 * for a removal, as if it had worked), like the file-based store does.
 *
 * @param database the account's database; the caller closes it, after the last call.
 */
internal class SqlOmemoStore(database: Database) : SqlOmemoPeerStore(database) {
    /** Loads the saved ratchet for one peer device. */
    override fun loadRawSession(userDevice: OmemoDevice, contactsDevice: OmemoDevice): SessionRecord? =
        database.peerBytes(userDevice, contactsDevice, SESSION)?.let { util.rawSessionFromBytes(it) }

    /** Loads the saved ratchets for all devices of a contact. */
    override fun loadAllRawSessionsOf(userDevice: OmemoDevice, contact: BareJid): Map<Int, SessionRecord> {
        val rows = database.query(
            "SELECT peer_device, session FROM omemo_peer_device WHERE $OWN AND peer_jid = ? AND session IS NOT NULL",
            *own(userDevice),
            contact.toString(),
        ) { it.getInt(1) to it.getBytes(2) }
        return rows.associate { (deviceId, bytes) -> deviceId to util.rawSessionFromBytes(bytes) }
    }

    /** Persists the ratchet after establishing or advancing a session. */
    override fun storeRawSession(userDevice: OmemoDevice, contactsDevice: OmemoDevice, session: SessionRecord) =
        database.setPeer(userDevice, contactsDevice, SESSION, util.rawSessionToBytes(session))

    /** Clears one ratchet while preserving the peer's cached identity. */
    override fun removeRawSession(userDevice: OmemoDevice, contactsDevice: OmemoDevice) =
        database.clearPeer(userDevice, contactsDevice, SESSION)

    /** Clears all ratchets for one contact. */
    override fun removeAllRawSessionsOf(userDevice: OmemoDevice, contact: BareJid) = quietly(Unit) {
        database.execute(
            "UPDATE omemo_peer_device SET session = NULL WHERE $OWN AND peer_jid = ?",
            *own(userDevice),
            contact.toString(),
        )
    }

    /** Checks whether the peer device has a negotiated ratchet. */
    override fun containsRawSession(userDevice: OmemoDevice, contactsDevice: OmemoDevice): Boolean =
        quietly(false) { database.peerBytes(userDevice, contactsDevice, SESSION) != null }

    /** Reads the active and inactive devices cached for a contact. */
    override fun loadCachedDeviceList(userDevice: OmemoDevice, contact: BareJid): OmemoCachedDeviceList {
        val row = database.query(
            "SELECT active, inactive FROM omemo_device_list WHERE $OWN AND peer_jid = ?",
            *own(userDevice),
            contact.toString(),
        ) { it.getString(1) to it.getString(2) }.firstOrNull()
        return OmemoCachedDeviceList().also { list ->
            list.activeDevices.addAll(row?.first.toIds())
            list.inactiveDevices.addAll(row?.second.toIds())
        }
    }

    /** Persists the device list used for encryption and device discovery. */
    override fun storeCachedDeviceList(
        userDevice: OmemoDevice,
        contact: BareJid?,
        contactsDeviceList: OmemoCachedDeviceList,
    ) {
        if (contact == null) return
        database.execute(
            "INSERT INTO omemo_device_list (own_jid, own_device, peer_jid, active, inactive) " +
                "VALUES (?, ?, ?, ?, ?) ON CONFLICT (own_jid, own_device, peer_jid) " +
                "DO UPDATE SET active = excluded.active, inactive = excluded.inactive",
            *own(userDevice),
            contact.toString(),
            contactsDeviceList.activeDevices.joinToString(","),
            contactsDeviceList.inactiveDevices.joinToString(","),
        )
    }
}

/** Persists peer identities, counters and timestamps alongside the ratchets that use them. */
internal abstract class SqlOmemoPeerStore(database: Database) : SqlOmemoPreKeyStore(database) {
    /** Reads the last identity seen for this peer device. */
    override fun loadOmemoIdentityKey(userDevice: OmemoDevice, contactsDevice: OmemoDevice): IdentityKey? =
        database.peerBytes(userDevice, contactsDevice, IDENTITY_KEY)?.let { util.identityKeyFromBytes(it) }

    /** Records the peer identity used to establish its session. */
    override fun storeOmemoIdentityKey(
        userDevice: OmemoDevice,
        contactsDevice: OmemoDevice,
        identityKey: IdentityKey,
    ) = database.setPeer(userDevice, contactsDevice, IDENTITY_KEY, util.identityKeyToBytes(identityKey))

    /** Forgets the cached identity without clearing other peer state. */
    override fun removeOmemoIdentityKey(userDevice: OmemoDevice, contactsDevice: OmemoDevice) =
        database.clearPeer(userDevice, contactsDevice, IDENTITY_KEY)

    /** Records the count used by Smack to detect read-only devices. */
    override fun storeOmemoMessageCounter(userDevice: OmemoDevice, contactsDevice: OmemoDevice, counter: Int) =
        database.setPeer(userDevice, contactsDevice, "message_counter", counter)

    /** Returns the count since the last reply, or zero for an unknown device. */
    override fun loadOmemoMessageCounter(userDevice: OmemoDevice, contactsDevice: OmemoDevice): Int =
        database.query("SELECT message_counter FROM omemo_peer_device WHERE $PEER", *peer(userDevice, contactsDevice)) {
            it.getInt(1)
        }.firstOrNull() ?: 0

    /** Records when the peer device was last heard from. */
    override fun setDateOfLastReceivedMessage(userDevice: OmemoDevice, contactsDevice: OmemoDevice, date: Date) =
        database.setPeer(userDevice, contactsDevice, "last_message_received", date.time)

    /** Reads the last-seen time for this peer device. */
    override fun getDateOfLastReceivedMessage(userDevice: OmemoDevice, contactsDevice: OmemoDevice): Date? =
        peerDate(userDevice, contactsDevice, "last_message_received")

    /** Records when the peer device appeared in its PEP device list. */
    override fun setDateOfLastDeviceIdPublication(userDevice: OmemoDevice, contactsDevice: OmemoDevice, date: Date) =
        database.setPeer(userDevice, contactsDevice, "last_device_id_publication", date.time)

    /** Reads the observed publication time for this peer device. */
    override fun getDateOfLastDeviceIdPublication(userDevice: OmemoDevice, contactsDevice: OmemoDevice): Date? =
        peerDate(userDevice, contactsDevice, "last_device_id_publication")

    /** Distinguishes an absent timestamp from a timestamp at the epoch. */
    private fun peerDate(user: OmemoDevice, contact: OmemoDevice, column: String): Date? =
        database.query("SELECT $column FROM omemo_peer_device WHERE $PEER", *peer(user, contact)) {
            it.getLong(1).takeUnless { _ -> it.wasNull() }
        }.firstOrNull()?.let(::Date)
}

/** Stores signed and one-time pre-keys for session establishment. */
internal abstract class SqlOmemoPreKeyStore(database: Database) : SqlOmemoIdentityStore(database) {
    /** Reads a one-time pre-key by id. */
    override fun loadOmemoPreKey(userDevice: OmemoDevice, preKeyId: Int): PreKeyRecord? =
        loadPreKeyBytes(userDevice, signed = false, preKeyId)?.let { util.preKeyFromBytes(it) }

    /** Keeps a one-time pre-key available to establish a session. */
    override fun storeOmemoPreKey(userDevice: OmemoDevice, preKeyId: Int, preKey: PreKeyRecord) =
        storePreKeyBytes(userDevice, signed = false, preKeyId, util.preKeyToBytes(preKey))

    /** Discards a consumed one-time pre-key. */
    override fun removeOmemoPreKey(userDevice: OmemoDevice, preKeyId: Int) =
        removePreKey(userDevice, signed = false, preKeyId)

    /** Lists one-time pre-keys in id order for bundle publication. */
    override fun loadOmemoPreKeys(userDevice: OmemoDevice): TreeMap<Int, PreKeyRecord> =
        loadPreKeys(userDevice, signed = false) { util.preKeyFromBytes(it) }

    /** Reads a signed pre-key by id. */
    override fun loadOmemoSignedPreKey(userDevice: OmemoDevice, signedPreKeyId: Int): SignedPreKeyRecord? =
        loadPreKeyBytes(userDevice, signed = true, signedPreKeyId)?.let { util.signedPreKeyFromBytes(it) }

    /** Lists signed pre-keys in id order for rotation. */
    override fun loadOmemoSignedPreKeys(userDevice: OmemoDevice): TreeMap<Int, SignedPreKeyRecord> =
        loadPreKeys(userDevice, signed = true) { util.signedPreKeyFromBytes(it) }

    /** Persists a signed pre-key before its bundle is published. */
    override fun storeOmemoSignedPreKey(
        userDevice: OmemoDevice,
        signedPreKeyId: Int,
        signedPreKey: SignedPreKeyRecord,
    ) = storePreKeyBytes(userDevice, signed = true, signedPreKeyId, util.signedPreKeyToBytes(signedPreKey))

    /** Discards a signed pre-key that Smack no longer needs. */
    override fun removeOmemoSignedPreKey(userDevice: OmemoDevice, signedPreKeyId: Int) =
        removePreKey(userDevice, signed = true, signedPreKeyId)

    /** Reads an encoded pre-key scoped by key type. */
    private fun loadPreKeyBytes(device: OmemoDevice, signed: Boolean, id: Int): ByteArray? = database.query(
        "SELECT data FROM omemo_prekey WHERE $OWN AND signed = ? AND key_id = ?", *own(device), signed, id,
    ) {
        it.getBytes(1)
    }.firstOrNull()

    /** Upserts a pre-key while keeping the other keys. */
    private fun storePreKeyBytes(device: OmemoDevice, signed: Boolean, id: Int, data: ByteArray) = database.execute(
        "INSERT OR REPLACE INTO omemo_prekey (own_jid, own_device, signed, key_id, data) VALUES (?, ?, ?, ?, ?)",
        *own(device),
        signed,
        id,
        data,
    )

    /** Deletes a pre-key from the requested key type only. */
    private fun removePreKey(device: OmemoDevice, signed: Boolean, id: Int) = quietly(Unit) {
        database.execute("DELETE FROM omemo_prekey WHERE $OWN AND signed = ? AND key_id = ?", *own(device), signed, id)
    }

    /** Reads the requested key type in a map ordered by key id. */
    private fun <T> loadPreKeys(device: OmemoDevice, signed: Boolean, parse: (ByteArray) -> T): TreeMap<Int, T> {
        val rows = database.query(
            "SELECT key_id, data FROM omemo_prekey WHERE $OWN AND signed = ?", *own(device), signed,
        ) {
            it.getInt(1) to it.getBytes(2)
        }
        return TreeMap<Int, T>().also { keys -> rows.forEach { (id, data) -> keys[id] = parse(data) } }
    }
}

/** Stores local identities and owns the lifecycle of each local device's persistent state. */
internal abstract class SqlOmemoIdentityStore(protected val database: Database) : SignalStore() {
    /** Encodes records in the format expected by Signal OMEMO. */
    protected val util = SignalOmemoKeyUtil()

    /** Uses the key encoding expected by the Signal OMEMO service. */
    override fun keyUtil(): SignalOmemoKeyUtil = util

    /** Lists devices with local state for this JID. */
    override fun localDeviceIdsOf(localUser: BareJid): SortedSet<Int> = quietly(TreeSet()) {
        val ids = database.query("SELECT own_device FROM omemo_own_device WHERE own_jid = ?", localUser.toString()) {
            it.getInt(1)
        }
        TreeSet(ids)
    }

    /** Reads the local device's long-lived identity. */
    override fun loadOmemoIdentityKeyPair(userDevice: OmemoDevice): IdentityKeyPair? =
        ownBytes(userDevice, "identity_key_pair")?.let { util.identityKeyPairFromBytes(it) }

    /** Persists the local device's identity across sign-ins. */
    override fun storeOmemoIdentityKeyPair(userDevice: OmemoDevice, identityKeyPair: IdentityKeyPair) =
        setOwn(userDevice, "identity_key_pair", util.identityKeyPairToBytes(identityKeyPair))

    /** Clears the local identity while retaining the device row. */
    override fun removeOmemoIdentityKeyPair(userDevice: OmemoDevice) = quietly(Unit) {
        database.execute("UPDATE omemo_own_device SET identity_key_pair = NULL WHERE $OWN", *own(userDevice))
    }

    /** Records when Smack rotated the local device's signed pre-key. */
    override fun setDateOfLastSignedPreKeyRenewal(userDevice: OmemoDevice, date: Date) =
        setOwn(userDevice, "last_signed_prekey_renewal", date.time)

    /** Reads the timestamp used to decide if the signed pre-key should rotate. */
    override fun getDateOfLastSignedPreKeyRenewal(userDevice: OmemoDevice): Date? =
        database.query("SELECT last_signed_prekey_renewal FROM omemo_own_device WHERE $OWN", *own(userDevice)) {
            it.getLong(1).takeUnless { _ -> it.wasNull() }
        }.firstOrNull()?.let(::Date)

    /** Atomically removes the state owned by one local device. */
    override fun purgeOwnDeviceKeys(userDevice: OmemoDevice) = quietly(Unit) {
        database.transaction { connection ->
            for (table in OWN_TABLES) {
                connection.prepareStatement("DELETE FROM $table WHERE $OWN").use {
                    it.setString(1, userDevice.jid.toString())
                    it.setInt(2, userDevice.deviceId)
                    it.executeUpdate()
                }
            }
        }
    }

    /** Reads an encoded value from the local device's row. */
    private fun ownBytes(device: OmemoDevice, column: String): ByteArray? =
        database.query("SELECT $column FROM omemo_own_device WHERE $OWN", *own(device)) { it.getBytes(1) }.firstOrNull()

    /** Updates one field without overwriting the local device's other state. */
    private fun setOwn(device: OmemoDevice, column: String, value: Any) = database.execute(
        "INSERT INTO omemo_own_device (own_jid, own_device, $column) VALUES (?, ?, ?) " +
            "ON CONFLICT (own_jid, own_device) DO UPDATE SET $column = excluded.$column",
        *own(device),
        value,
    )
}

/** Reads an encoded value from one peer device row. */
private fun Database.peerBytes(user: OmemoDevice, contact: OmemoDevice, column: String): ByteArray? =
    query("SELECT $column FROM omemo_peer_device WHERE $PEER", *peer(user, contact)) {
        it.getBytes(1)
    }.firstOrNull()

/** Updates one peer field without overwriting the other session state. */
private fun Database.setPeer(user: OmemoDevice, contact: OmemoDevice, column: String, value: Any) = execute(
    "INSERT INTO omemo_peer_device (own_jid, own_device, peer_jid, peer_device, $column) " +
        "VALUES (?, ?, ?, ?, ?) ON CONFLICT (own_jid, own_device, peer_jid, peer_device) " +
        "DO UPDATE SET $column = excluded.$column",
    *peer(user, contact),
    value,
)

/** Clears one field while preserving the rest of the device's state. */
private fun Database.clearPeer(user: OmemoDevice, contact: OmemoDevice, column: String) = quietly(Unit) {
    execute("UPDATE omemo_peer_device SET $column = NULL WHERE $PEER", *peer(user, contact))
}

/** Executes a write with the Unit return type Smack expects. */
private fun Database.execute(sql: String, vararg parameters: Any) {
    update(sql, *parameters)
}

/** The parameters naming [device], our own. */
private fun own(device: OmemoDevice): Array<Any> = arrayOf(device.jid.toString(), device.deviceId)

/** The parameters naming [contact]'s device as seen from [user]'s. */
private fun peer(user: OmemoDevice, contact: OmemoDevice): Array<Any> =
    arrayOf(*own(user), contact.jid.toString(), contact.deviceId)

/** Runs [block]; for methods that can't throw, a failure is logged and [fallback] is the answer. */
private fun <T> quietly(fallback: T, block: () -> T): T = try {
    block()
} catch (e: DatabaseException) {
    logger.warn("OMEMO store: {}", e.message)
    fallback
}

/** Reports operations that Smack's store interface requires to return a fallback. */
private val logger = LoggerFactory.getLogger(SqlOmemoStore::class.java)

/** The column for the last known peer identity. */
private const val IDENTITY_KEY = "identity_key"

/** The column for the peer device's serialized ratchet. */
private const val SESSION = "session"

/** Selects the rows of one own device, bound to [own]. */
private const val OWN = "own_jid = ? AND own_device = ?"

/** Selects the rows of one peer device, bound to [peer]. */
private const val PEER = "$OWN AND peer_jid = ? AND peer_device = ?"

/** The tables cleared together when a local device is removed. */
private val OWN_TABLES = listOf("omemo_prekey", "omemo_peer_device", "omemo_device_list", "omemo_own_device")

/** The device ids in [this], a comma-separated list as stored. */
private fun String?.toIds(): List<Int> = this.orEmpty().split(",").mapNotNull(String::toIntOrNull)
