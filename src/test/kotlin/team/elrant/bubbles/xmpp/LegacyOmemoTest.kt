package team.elrant.bubbles.xmpp

import org.jivesoftware.smackx.omemo.internal.OmemoCachedDeviceList
import org.jivesoftware.smackx.omemo.internal.OmemoDevice
import org.jivesoftware.smackx.omemo.signal.SignalFileBasedOmemoStore
import org.jivesoftware.smackx.omemo.signal.SignalOmemoKeyUtil
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.jxmpp.jid.impl.JidCreate
import org.whispersystems.libsignal.state.SessionRecord
import team.elrant.bubbles.store.Database
import team.elrant.bubbles.store.KeyWrap
import java.nio.file.Files
import java.nio.file.Path
import java.util.Date
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Tests of [LegacyOmemo]: a key store written by Smack's own file-based store arrives complete in the database. */
class LegacyOmemoTest {
    @TempDir
    lateinit var directory: Path

    private val util = SignalOmemoKeyUtil()
    private val me = OmemoDevice(JidCreate.bareFrom("me@example.org"), 111)
    private val friend = OmemoDevice(JidCreate.bareFrom("friend.name@chat.example.org"), 222)
    private val friendsOther = OmemoDevice(friend.jid, 333)
    private val stranger = OmemoDevice(JidCreate.bareFrom("stranger@example.net"), 444)
    private lateinit var database: Database
    private lateinit var old: SignalFileBasedOmemoStore
    private val pair = util.generateOmemoIdentityKeyPair()
    private val peerIdentity = util.identityKeyFromPair(util.generateOmemoIdentityKeyPair())

    @BeforeEach
    fun setUp() {
        database = Database.open(directory.resolve("new.db"), KeyWrap.random())
        old = SignalFileBasedOmemoStore(directory.resolve("old").toFile())
        old.storeOmemoIdentityKeyPair(me, pair)
        util.generateOmemoPreKeys(1, 4).forEach { (id, key) -> old.storeOmemoPreKey(me, id, key) }
        old.storeOmemoSignedPreKey(me, 7, util.generateOmemoSignedPreKey(pair, 7))
        old.setDateOfLastSignedPreKeyRenewal(me, Date(12_345))
        old.storeCachedDeviceList(me, friend.jid, OmemoCachedDeviceList(setOf(222, 333), setOf(5)))
        old.storeOmemoIdentityKey(me, friend, peerIdentity)
        old.storeRawSession(me, friend, SessionRecord())
        old.storeOmemoMessageCounter(me, friend, 9)
        old.setDateOfLastReceivedMessage(me, friend, Date(77_000))
        old.setDateOfLastDeviceIdPublication(me, friend, Date(88_000))
        old.storeRawSession(me, friendsOther, SessionRecord())
        old.storeCachedDeviceList(me, stranger.jid, OmemoCachedDeviceList(setOf(444), emptySet()))
        old.storeOmemoIdentityKey(me, stranger, peerIdentity)
    }

    @AfterEach
    fun tearDown() = database.close()

    private fun import() = LegacyOmemo.importDirectory(directory.resolve("old"), database)

    @Test
    fun `own keys and dates arrive`() {
        import()
        val store = SqlOmemoStore(database)
        assertEquals(sortedSetOf(111), store.localDeviceIdsOf(me.jid))
        assertContentEquals(pair.serialize(), store.loadOmemoIdentityKeyPair(me)?.serialize())
        assertEquals(listOf(1, 2, 3, 4), store.loadOmemoPreKeys(me).keys.toList())
        val signed = old.loadOmemoSignedPreKey(me, 7)?.serialize()
        assertContentEquals(signed, store.loadOmemoSignedPreKey(me, 7)?.serialize())
        assertEquals(Date(12_345), store.getDateOfLastSignedPreKeyRenewal(me))
    }

    @Test
    fun `contacts arrive complete`() {
        import()
        val store = SqlOmemoStore(database)
        val list = store.loadCachedDeviceList(me, friend.jid)
        assertEquals(setOf(222, 333), list.activeDevices)
        assertEquals(setOf(5), list.inactiveDevices)
        assertContentEquals(peerIdentity.serialize(), store.loadOmemoIdentityKey(me, friend)?.serialize())
        assertEquals(setOf(222, 333), store.loadAllRawSessionsOf(me, friend.jid).keys)
        assertEquals(9, store.loadOmemoMessageCounter(me, friend))
        assertEquals(Date(77_000), store.getDateOfLastReceivedMessage(me, friend))
        assertEquals(Date(88_000), store.getDateOfLastDeviceIdPublication(me, friend))
        assertEquals(setOf(444), store.loadCachedDeviceList(me, stranger.jid).activeDevices)
        assertNotNull(store.loadOmemoIdentityKey(me, stranger))
        assertNull(store.loadRawSession(me, stranger))
    }

    @Test
    fun `old trust fills in only`() {
        Files.writeString(
            directory.resolve("old/trust.json"),
            """{"entries":{"friend.name@chat.example.org:222":{"fingerprint":"AA","state":"trusted"},""" +
                """"stranger@example.net:444":{"fingerprint":"BB","state":"untrusted"},"broken":{"state":"x"}}}""",
        )
        database.update("INSERT INTO omemo_trust VALUES ('stranger@example.net', 444, 'CC', 'trusted')")
        import()
        val rows = database.query("SELECT device_jid, device_id, fingerprint, state FROM omemo_trust ORDER BY 1") {
            listOf(it.getString(1), it.getInt(2).toString(), it.getString(3), it.getString(4))
        }
        assertEquals(
            listOf(
                listOf("friend.name@chat.example.org", "222", "AA", "trusted"),
                listOf("stranger@example.net", "444", "CC", "trusted"),
            ),
            rows,
        )
    }

    @Test
    fun `a failed import rolls back`() {
        Files.writeString(directory.resolve("old/trust.json"), "this is not json")
        assertFailsWith<java.io.IOException> { import() }
        assertEquals(0, database.queryInt("SELECT count(*) FROM omemo_own_device"))
        assertEquals(0, database.queryInt("SELECT count(*) FROM omemo_peer_device"))
    }

    @Test
    fun `an empty directory is fine`() {
        Files.createDirectories(directory.resolve("empty"))
        LegacyOmemo.importDirectory(directory.resolve("empty"), database)
        assertEquals(0, database.queryInt("SELECT count(*) FROM omemo_own_device"))
    }
}
