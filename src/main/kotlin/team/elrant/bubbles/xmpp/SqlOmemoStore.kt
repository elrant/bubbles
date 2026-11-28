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
import java.sql.ResultSet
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
class SqlOmemoStore(private val database: Database) : SignalStore() {
    private val util = SignalOmemoKeyUtil()

    override fun keyUtil(): SignalOmemoKeyUtil = util

    override fun localDeviceIdsOf(localUser: BareJid): SortedSet<Int> = quietly(TreeSet()) {
        val ids = select("SELECT own_device FROM omemo_own_device WHERE own_jid = ?", localUser.toString()) {
            it.getInt(1)
        }
        TreeSet(ids)
    }

    override fun loadOmemoIdentityKeyPair(userDevice: OmemoDevice): IdentityKeyPair? =
        ownBytes(userDevice, "identity_key_pair")?.let { util.identityKeyPairFromBytes(it) }

    override fun storeOmemoIdentityKeyPair(userDevice: OmemoDevice, identityKeyPair: IdentityKeyPair) =
        setOwn(userDevice, "identity_key_pair", util.identityKeyPairToBytes(identityKeyPair))

    override fun removeOmemoIdentityKeyPair(userDevice: OmemoDevice) = quietly(Unit) {
        execute("UPDATE omemo_own_device SET identity_key_pair = NULL WHERE $OWN", *own(userDevice))
    }

    override fun loadOmemoIdentityKey(userDevice: OmemoDevice, contactsDevice: OmemoDevice): IdentityKey? =
        peerBytes(userDevice, contactsDevice, IDENTITY_KEY)?.let { util.identityKeyFromBytes(it) }

    override fun storeOmemoIdentityKey(
        userDevice: OmemoDevice,
        contactsDevice: OmemoDevice,
        identityKey: IdentityKey,
    ) = setPeer(userDevice, contactsDevice, IDENTITY_KEY, util.identityKeyToBytes(identityKey))

    override fun removeOmemoIdentityKey(userDevice: OmemoDevice, contactsDevice: OmemoDevice) =
        clearPeer(userDevice, contactsDevice, IDENTITY_KEY)

    override fun storeOmemoMessageCounter(userDevice: OmemoDevice, contactsDevice: OmemoDevice, counter: Int) =
        setPeer(userDevice, contactsDevice, "message_counter", counter)

    override fun loadOmemoMessageCounter(userDevice: OmemoDevice, contactsDevice: OmemoDevice): Int =
        select("SELECT message_counter FROM omemo_peer_device WHERE $PEER", *peer(userDevice, contactsDevice)) {
            it.getInt(1)
        }.firstOrNull() ?: 0

    override fun setDateOfLastReceivedMessage(userDevice: OmemoDevice, contactsDevice: OmemoDevice, date: Date) =
        setPeer(userDevice, contactsDevice, "last_message_received", date.time)

    override fun getDateOfLastReceivedMessage(userDevice: OmemoDevice, contactsDevice: OmemoDevice): Date? =
        peerDate(userDevice, contactsDevice, "last_message_received")

    override fun setDateOfLastDeviceIdPublication(userDevice: OmemoDevice, contactsDevice: OmemoDevice, date: Date) =
        setPeer(userDevice, contactsDevice, "last_device_id_publication", date.time)

    override fun getDateOfLastDeviceIdPublication(userDevice: OmemoDevice, contactsDevice: OmemoDevice): Date? =
        peerDate(userDevice, contactsDevice, "last_device_id_publication")

    override fun setDateOfLastSignedPreKeyRenewal(userDevice: OmemoDevice, date: Date) =
        setOwn(userDevice, "last_signed_prekey_renewal", date.time)

    override fun getDateOfLastSignedPreKeyRenewal(userDevice: OmemoDevice): Date? =
        select("SELECT last_signed_prekey_renewal FROM omemo_own_device WHERE $OWN", *own(userDevice)) {
            it.getLong(1).takeUnless { _ -> it.wasNull() }
        }.firstOrNull()?.let(::Date)

    override fun loadOmemoPreKey(userDevice: OmemoDevice, preKeyId: Int): PreKeyRecord? =
        loadPreKeyBytes(userDevice, signed = false, preKeyId)?.let { util.preKeyFromBytes(it) }

    override fun storeOmemoPreKey(userDevice: OmemoDevice, preKeyId: Int, preKey: PreKeyRecord) =
        storePreKeyBytes(userDevice, signed = false, preKeyId, util.preKeyToBytes(preKey))

    override fun removeOmemoPreKey(userDevice: OmemoDevice, preKeyId: Int) =
        removePreKey(userDevice, signed = false, preKeyId)

    override fun loadOmemoPreKeys(userDevice: OmemoDevice): TreeMap<Int, PreKeyRecord> =
        loadPreKeys(userDevice, signed = false) { util.preKeyFromBytes(it) }

    override fun loadOmemoSignedPreKey(userDevice: OmemoDevice, signedPreKeyId: Int): SignedPreKeyRecord? =
        loadPreKeyBytes(userDevice, signed = true, signedPreKeyId)?.let { util.signedPreKeyFromBytes(it) }

    override fun loadOmemoSignedPreKeys(userDevice: OmemoDevice): TreeMap<Int, SignedPreKeyRecord> =
        loadPreKeys(userDevice, signed = true) { util.signedPreKeyFromBytes(it) }

    override fun storeOmemoSignedPreKey(
        userDevice: OmemoDevice,
        signedPreKeyId: Int,
        signedPreKey: SignedPreKeyRecord,
    ) = storePreKeyBytes(userDevice, signed = true, signedPreKeyId, util.signedPreKeyToBytes(signedPreKey))

    override fun removeOmemoSignedPreKey(userDevice: OmemoDevice, signedPreKeyId: Int) =
        removePreKey(userDevice, signed = true, signedPreKeyId)

    override fun loadRawSession(userDevice: OmemoDevice, contactsDevice: OmemoDevice): SessionRecord? =
        peerBytes(userDevice, contactsDevice, SESSION)?.let { util.rawSessionFromBytes(it) }

    override fun loadAllRawSessionsOf(userDevice: OmemoDevice, contact: BareJid): Map<Int, SessionRecord> {
        val rows = select(
            "SELECT peer_device, session FROM omemo_peer_device WHERE $OWN AND peer_jid = ? AND session IS NOT NULL",
            *own(userDevice),
            contact.toString(),
        ) { it.getInt(1) to it.getBytes(2) }
        return rows.associate { (deviceId, bytes) -> deviceId to util.rawSessionFromBytes(bytes) }
    }

    override fun storeRawSession(userDevice: OmemoDevice, contactsDevice: OmemoDevice, session: SessionRecord) =
        setPeer(userDevice, contactsDevice, SESSION, util.rawSessionToBytes(session))

    override fun removeRawSession(userDevice: OmemoDevice, contactsDevice: OmemoDevice) =
        clearPeer(userDevice, contactsDevice, SESSION)

    override fun removeAllRawSessionsOf(userDevice: OmemoDevice, contact: BareJid) = quietly(Unit) {
        execute(
            "UPDATE omemo_peer_device SET session = NULL WHERE $OWN AND peer_jid = ?",
            *own(userDevice),
            contact.toString(),
        )
    }

    override fun containsRawSession(userDevice: OmemoDevice, contactsDevice: OmemoDevice): Boolean =
        quietly(false) { peerBytes(userDevice, contactsDevice, SESSION) != null }

    override fun loadCachedDeviceList(userDevice: OmemoDevice, contact: BareJid): OmemoCachedDeviceList {
        val row = select(
            "SELECT active, inactive FROM omemo_device_list WHERE $OWN AND peer_jid = ?",
            *own(userDevice),
            contact.toString(),
        ) { it.getString(1) to it.getString(2) }.firstOrNull()
        return OmemoCachedDeviceList().also { list ->
            list.activeDevices.addAll(row?.first.toIds())
            list.inactiveDevices.addAll(row?.second.toIds())
        }
    }

    override fun storeCachedDeviceList(
        userDevice: OmemoDevice,
        contact: BareJid?,
        contactsDeviceList: OmemoCachedDeviceList,
    ) {
        if (contact == null) return
        execute(
            "INSERT INTO omemo_device_list (own_jid, own_device, peer_jid, active, inactive) " +
                "VALUES (?, ?, ?, ?, ?) ON CONFLICT (own_jid, own_device, peer_jid) " +
                "DO UPDATE SET active = excluded.active, inactive = excluded.inactive",
            *own(userDevice),
            contact.toString(),
            contactsDeviceList.activeDevices.joinToString(","),
            contactsDeviceList.inactiveDevices.joinToString(","),
        )
    }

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

    private fun ownBytes(device: OmemoDevice, column: String): ByteArray? =
        select("SELECT $column FROM omemo_own_device WHERE $OWN", *own(device)) { it.getBytes(1) }.firstOrNull()

    private fun setOwn(device: OmemoDevice, column: String, value: Any) = execute(
        "INSERT INTO omemo_own_device (own_jid, own_device, $column) VALUES (?, ?, ?) " +
            "ON CONFLICT (own_jid, own_device) DO UPDATE SET $column = excluded.$column",
        *own(device),
        value,
    )

    private fun peerBytes(user: OmemoDevice, contact: OmemoDevice, column: String): ByteArray? =
        select("SELECT $column FROM omemo_peer_device WHERE $PEER", *peer(user, contact)) {
            it.getBytes(1)
        }.firstOrNull()

    private fun peerDate(user: OmemoDevice, contact: OmemoDevice, column: String): Date? =
        select("SELECT $column FROM omemo_peer_device WHERE $PEER", *peer(user, contact)) {
            it.getLong(1).takeUnless { _ -> it.wasNull() }
        }.firstOrNull()?.let(::Date)

    private fun setPeer(user: OmemoDevice, contact: OmemoDevice, column: String, value: Any) = execute(
        "INSERT INTO omemo_peer_device (own_jid, own_device, peer_jid, peer_device, $column) " +
            "VALUES (?, ?, ?, ?, ?) ON CONFLICT (own_jid, own_device, peer_jid, peer_device) " +
            "DO UPDATE SET $column = excluded.$column",
        *peer(user, contact),
        value,
    )

    private fun clearPeer(user: OmemoDevice, contact: OmemoDevice, column: String) = quietly(Unit) {
        execute("UPDATE omemo_peer_device SET $column = NULL WHERE $PEER", *peer(user, contact))
    }

    private fun loadPreKeyBytes(device: OmemoDevice, signed: Boolean, id: Int): ByteArray? =
        select("SELECT data FROM omemo_prekey WHERE $OWN AND signed = ? AND key_id = ?", *own(device), signed, id) {
            it.getBytes(1)
        }.firstOrNull()

    private fun storePreKeyBytes(device: OmemoDevice, signed: Boolean, id: Int, data: ByteArray) = execute(
        "INSERT OR REPLACE INTO omemo_prekey (own_jid, own_device, signed, key_id, data) VALUES (?, ?, ?, ?, ?)",
        *own(device),
        signed,
        id,
        data,
    )

    private fun removePreKey(device: OmemoDevice, signed: Boolean, id: Int) = quietly(Unit) {
        execute("DELETE FROM omemo_prekey WHERE $OWN AND signed = ? AND key_id = ?", *own(device), signed, id)
    }

    private fun <T> loadPreKeys(device: OmemoDevice, signed: Boolean, parse: (ByteArray) -> T): TreeMap<Int, T> {
        val rows = select("SELECT key_id, data FROM omemo_prekey WHERE $OWN AND signed = ?", *own(device), signed) {
            it.getInt(1) to it.getBytes(2)
        }
        return TreeMap<Int, T>().also { keys -> rows.forEach { (id, data) -> keys[id] = parse(data) } }
    }

    private fun <T> select(sql: String, vararg parameters: Any, read: (ResultSet) -> T): List<T> =
        database.query(sql, *parameters, read = read)

    private fun execute(sql: String, vararg parameters: Any) {
        database.update(sql, *parameters)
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

    private companion object {
        val logger = LoggerFactory.getLogger(SqlOmemoStore::class.java)

        const val IDENTITY_KEY = "identity_key"
        const val SESSION = "session"

        /** Selects the rows of one own device; bound to [own]. */
        const val OWN = "own_jid = ? AND own_device = ?"

        /** Selects the rows of one peer device; bound to [peer]. */
        const val PEER = "$OWN AND peer_jid = ? AND peer_device = ?"

        /** The tables with a row set per own device, which [purgeOwnDeviceKeys] clears. */
        val OWN_TABLES = listOf("omemo_prekey", "omemo_peer_device", "omemo_device_list", "omemo_own_device")

        /** The device ids in [this], a comma separated list as stored. */
        fun String?.toIds(): List<Int> = this.orEmpty().split(",").mapNotNull(String::toIntOrNull)
    }
}
