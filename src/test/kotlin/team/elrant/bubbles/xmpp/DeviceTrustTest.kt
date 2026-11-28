package team.elrant.bubbles.xmpp

import org.jivesoftware.smackx.omemo.internal.OmemoDevice
import org.jivesoftware.smackx.omemo.trust.OmemoFingerprint
import org.jivesoftware.smackx.omemo.trust.TrustState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.jxmpp.jid.impl.JidCreate
import team.elrant.bubbles.store.Database
import team.elrant.bubbles.store.KeyWrap
import java.nio.file.Path
import kotlin.test.assertEquals

/** Tests of [DeviceTrust] on a real database: first use, approval, changed fingerprints and persistence. */
class DeviceTrustTest {
    @TempDir
    lateinit var directory: Path

    private val key = KeyWrap.random()
    private val device = OmemoDevice(JidCreate.bareFrom("friend@example.org"), 5)
    private val fingerprint = OmemoFingerprint("A".repeat(64))
    private lateinit var database: Database
    private var approval = false

    @BeforeEach
    fun open() {
        database = Database.open(directory.resolve("trust.db"), key)
    }

    @AfterEach
    fun close() = database.close()

    private fun trust() = DeviceTrust(database, requireApproval = { approval })

    @Test
    fun `trusted on first use`() {
        assertEquals(TrustState.trusted, trust().getTrust(device, fingerprint))
    }

    @Test
    fun `approval holds a new device`() {
        approval = true
        val trust = trust()
        assertEquals(TrustState.undecided, trust.getTrust(device, fingerprint))
        assertEquals(TrustState.undecided, trust.peek(device, fingerprint))
    }

    @Test
    fun `decisions survive a restart`() {
        trust().setTrust(device, fingerprint, TrustState.untrusted)
        database.close()
        open()
        assertEquals(TrustState.untrusted, trust().getTrust(device, fingerprint))
    }

    @Test
    fun `new fingerprint undecided`() {
        val trust = trust()
        trust.setTrust(device, fingerprint, TrustState.trusted)
        assertEquals(TrustState.undecided, trust.getTrust(device, OmemoFingerprint("B".repeat(64))))
    }

    @Test
    fun `deciding again replaces`() {
        val trust = trust()
        trust.setTrust(device, fingerprint, TrustState.trusted)
        trust.setTrust(device, fingerprint, TrustState.untrusted)
        database.close()
        open()
        assertEquals(TrustState.untrusted, trust().peek(device, fingerprint))
        assertEquals(1, database.queryInt("SELECT count(*) FROM omemo_trust"))
    }
}
