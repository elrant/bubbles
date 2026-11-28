package team.elrant.bubbles.xmpp

import org.jivesoftware.smackx.omemo.internal.OmemoCachedDeviceList
import org.jivesoftware.smackx.omemo.internal.OmemoDevice
import org.jivesoftware.smackx.omemo.signal.SignalOmemoKeyUtil
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.jxmpp.jid.impl.JidCreate
import org.whispersystems.libsignal.state.SessionRecord
import team.elrant.bubbles.store.Database
import team.elrant.bubbles.store.KeyWrap
import java.nio.file.Path
import java.util.Date
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tests of [SqlOmemoStore] with real libsignal keys in a real encrypted database. */
class SqlOmemoStoreTest {
    @TempDir
    lateinit var directory: Path

    private val key = KeyWrap.random()
    private val util = SignalOmemoKeyUtil()
    private val me = OmemoDevice(JidCreate.bareFrom("me@example.org"), 111)
    private val friend = OmemoDevice(JidCreate.bareFrom("friend@example.org"), 222)
    private val friendsOther = OmemoDevice(JidCreate.bareFrom("friend@example.org"), 333)
    private lateinit var database: Database
    private lateinit var store: SqlOmemoStore

    @BeforeEach
    fun open() {
        database = Database.open(directory.resolve("omemo.db"), key)
        store = SqlOmemoStore(database)
    }

    @AfterEach
    fun close() = database.close()

    /** Closes and reopens the database, as a restart would. */
    private fun restart() {
        database.close()
        open()
    }

    @Test
    fun `nothing stored gives nulls`() {
        assertNull(store.loadOmemoIdentityKeyPair(me))
        assertNull(store.loadOmemoIdentityKey(me, friend))
        assertNull(store.loadRawSession(me, friend))
        assertNull(store.loadOmemoPreKey(me, 1))
        assertNull(store.loadOmemoSignedPreKey(me, 1))
        assertNull(store.getDateOfLastReceivedMessage(me, friend))
        assertNull(store.getDateOfLastDeviceIdPublication(me, friend))
        assertNull(store.getDateOfLastSignedPreKeyRenewal(me))
        assertEquals(0, store.loadOmemoMessageCounter(me, friend))
        assertFalse(store.containsRawSession(me, friend))
        assertTrue(store.localDeviceIdsOf(me.jid).isEmpty())
        assertTrue(store.loadOmemoPreKeys(me).isEmpty())
        assertTrue(store.loadAllRawSessionsOf(me, friend.jid).isEmpty())
        val list = store.loadCachedDeviceList(me, friend.jid)
        assertTrue(list.activeDevices.isEmpty() && list.inactiveDevices.isEmpty())
    }

    @Test
    fun `identity pair survives restart`() {
        val pair = util.generateOmemoIdentityKeyPair()
        store.storeOmemoIdentityKeyPair(me, pair)
        restart()
        assertContentEquals(pair.serialize(), store.loadOmemoIdentityKeyPair(me)?.serialize())
        assertEquals(sortedSetOf(111), store.localDeviceIdsOf(me.jid))
    }

    @Test
    fun `removing the pair keeps dates`() {
        store.storeOmemoIdentityKeyPair(me, util.generateOmemoIdentityKeyPair())
        store.setDateOfLastSignedPreKeyRenewal(me, Date(1_000))
        store.removeOmemoIdentityKeyPair(me)
        assertNull(store.loadOmemoIdentityKeyPair(me))
        assertEquals(Date(1_000), store.getDateOfLastSignedPreKeyRenewal(me))
    }

    @Test
    fun `pre keys store remove list`() {
        val keys = util.generateOmemoPreKeys(5, 3)
        keys.forEach { (id, preKey) -> store.storeOmemoPreKey(me, id, preKey) }
        restart()
        assertEquals(listOf(5, 6, 7), store.loadOmemoPreKeys(me).keys.toList())
        assertContentEquals(keys[6]!!.serialize(), store.loadOmemoPreKey(me, 6)?.serialize())
        store.removeOmemoPreKey(me, 6)
        assertNull(store.loadOmemoPreKey(me, 6))
        assertEquals(listOf(5, 7), store.loadOmemoPreKeys(me).keys.toList())
    }

    @Test
    fun `signed and plain ids differ`() {
        val pair = util.generateOmemoIdentityKeyPair()
        val signed = util.generateOmemoSignedPreKey(pair, 1)
        store.storeOmemoSignedPreKey(me, 1, signed)
        store.storeOmemoPreKey(me, 1, util.generateOmemoPreKeys(1, 1)[1]!!)
        assertContentEquals(signed.serialize(), store.loadOmemoSignedPreKey(me, 1)?.serialize())
        assertEquals(1, store.loadOmemoSignedPreKeys(me).size)
        assertEquals(1, store.loadOmemoPreKeys(me).size)
        store.removeOmemoSignedPreKey(me, 1)
        assertNull(store.loadOmemoSignedPreKey(me, 1))
        assertNotNull(store.loadOmemoPreKey(me, 1))
    }

    @Test
    fun `peer values are independent`() {
        val session = SessionRecord()
        store.storeRawSession(me, friend, session)
        store.setDateOfLastReceivedMessage(me, friend, Date(5_000))
        store.storeOmemoMessageCounter(me, friend, 7)
        store.setDateOfLastDeviceIdPublication(me, friend, Date(6_000))
        restart()
        assertContentEquals(session.serialize(), store.loadRawSession(me, friend)?.serialize())
        assertEquals(Date(5_000), store.getDateOfLastReceivedMessage(me, friend))
        assertEquals(7, store.loadOmemoMessageCounter(me, friend))
        assertEquals(Date(6_000), store.getDateOfLastDeviceIdPublication(me, friend))
        assertNull(store.loadRawSession(me, friendsOther))
        assertEquals(0, store.loadOmemoMessageCounter(me, friendsOther))
    }

    @Test
    fun `peer identity key per device`() {
        val identity = util.identityKeyFromPair(util.generateOmemoIdentityKeyPair())
        store.storeOmemoIdentityKey(me, friend, identity)
        assertContentEquals(identity.serialize(), store.loadOmemoIdentityKey(me, friend)?.serialize())
        assertNull(store.loadOmemoIdentityKey(me, friendsOther))
        store.removeOmemoIdentityKey(me, friend)
        assertNull(store.loadOmemoIdentityKey(me, friend))
    }

    @Test
    fun `sessions list and remove`() {
        store.storeRawSession(me, friend, SessionRecord())
        store.storeRawSession(me, friendsOther, SessionRecord())
        assertTrue(store.containsRawSession(me, friend))
        assertEquals(setOf(222, 333), store.loadAllRawSessionsOf(me, friend.jid).keys)
        store.removeRawSession(me, friend)
        assertFalse(store.containsRawSession(me, friend))
        assertEquals(setOf(333), store.loadAllRawSessionsOf(me, friend.jid).keys)
        store.removeAllRawSessionsOf(me, friend.jid)
        assertTrue(store.loadAllRawSessionsOf(me, friend.jid).isEmpty())
    }

    @Test
    fun `a removed session keeps count`() {
        store.storeRawSession(me, friend, SessionRecord())
        store.storeOmemoMessageCounter(me, friend, 4)
        store.removeRawSession(me, friend)
        assertEquals(4, store.loadOmemoMessageCounter(me, friend))
    }

    @Test
    fun `device lists replace`() {
        store.storeCachedDeviceList(me, friend.jid, OmemoCachedDeviceList(setOf(1, 2), setOf(9)))
        restart()
        var list = store.loadCachedDeviceList(me, friend.jid)
        assertEquals(setOf(1, 2), list.activeDevices)
        assertEquals(setOf(9), list.inactiveDevices)
        store.storeCachedDeviceList(me, friend.jid, OmemoCachedDeviceList(emptySet(), setOf(1, 2, 9)))
        list = store.loadCachedDeviceList(me, friend.jid)
        assertTrue(list.activeDevices.isEmpty())
        assertEquals(setOf(1, 2, 9), list.inactiveDevices)
    }

    @Test
    fun `purge keeps other devices`() {
        val other = OmemoDevice(me.jid, 999)
        for (device in listOf(me, other)) {
            store.storeOmemoIdentityKeyPair(device, util.generateOmemoIdentityKeyPair())
            store.storeOmemoPreKey(device, 1, util.generateOmemoPreKeys(1, 1)[1]!!)
            store.storeRawSession(device, friend, SessionRecord())
            store.storeCachedDeviceList(device, friend.jid, OmemoCachedDeviceList(setOf(1), emptySet()))
        }
        store.purgeOwnDeviceKeys(me)
        assertEquals(sortedSetOf(999), store.localDeviceIdsOf(me.jid))
        assertNull(store.loadOmemoIdentityKeyPair(me))
        assertTrue(store.loadOmemoPreKeys(me).isEmpty())
        assertFalse(store.containsRawSession(me, friend))
        assertTrue(store.loadCachedDeviceList(me, friend.jid).activeDevices.isEmpty())
        assertNotNull(store.loadOmemoIdentityKeyPair(other))
        assertEquals(1, store.loadOmemoPreKeys(other).size)
        assertTrue(store.containsRawSession(other, friend))
        assertEquals(setOf(1), store.loadCachedDeviceList(other, friend.jid).activeDevices)
    }

    @Test
    fun `keys are not in the file`() {
        val pair = util.generateOmemoIdentityKeyPair()
        store.storeOmemoIdentityKeyPair(me, pair)
        database.close()
        val bytes = java.nio.file.Files.readAllBytes(directory.resolve("omemo.db"))
        val serialized = pair.serialize()
        val at = (0..bytes.size - serialized.size).firstOrNull { start ->
            serialized.indices.all { bytes[start + it] == serialized[it] }
        }
        assertNull(at, "the serialized key pair is in the file at $at")
        open()
    }
}
