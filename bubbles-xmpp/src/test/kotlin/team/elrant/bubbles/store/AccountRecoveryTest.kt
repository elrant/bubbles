package team.elrant.bubbles.store

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tests of [AccountRecovery] against a real database file and an in-memory keyring. */
class AccountRecoveryTest {
    @TempDir
    lateinit var directory: Path

    private val secrets = FakeSecrets()
    private val cheap = Argon2Cost(memoryKib = 64, iterations = 1)
    private val databaseFile by lazy { directory.resolve("a.db") }
    private val keys by lazy { DatabaseKeys(directory.resolve("a.keys"), secrets) }
    private val recovery by lazy { AccountRecovery(databaseFile, keys) }

    /** A first start: the key is made and the database created with it. */
    private fun firstStart() {
        assertEquals(KeyState.Ready(needsRecoveryKey = true), recovery.check())
        Database.open(databaseFile, secrets.stored!!).close()
    }

    @Test
    fun `recovery key needs confirming`() {
        firstStart()
        recovery.newRecoveryKey()
        assertEquals(KeyState.Ready(needsRecoveryKey = true), recovery.check())
        recovery.confirmRecoveryKey()
        assertEquals(KeyState.Ready(needsRecoveryKey = false), recovery.check())
        recovery.newRecoveryKey()
        assertEquals(KeyState.Ready(needsRecoveryKey = true), recovery.check())
    }

    @Test
    fun `confirming needs a key`() {
        firstStart()
        recovery.confirmRecoveryKey()
        assertEquals(KeyState.Ready(needsRecoveryKey = true), recovery.check())
    }

    @Test
    fun `recovery key unlocks`() {
        firstStart()
        val code = recovery.newRecoveryKey()
        secrets.stored = null
        assertEquals(KeyState.Locked(hasRecoveryKey = true, hasPassphrase = false), recovery.check())
        assertEquals(UnlockResult.Malformed, recovery.unlockWithRecoveryKey("not a key"))
        val other = KeyWrap.encodeRecoveryKey(KeyWrap.random())
        assertEquals(UnlockResult.Wrong, recovery.unlockWithRecoveryKey(other))
        assertEquals(UnlockResult.Unlocked, recovery.unlockWithRecoveryKey(code.lowercase()))
    }

    @Test
    fun `passphrase unlocks`() {
        firstStart()
        recovery.setPassphrase("correct horse".toCharArray(), cheap)
        secrets.stored = null
        assertEquals(KeyState.Locked(hasRecoveryKey = false, hasPassphrase = true), recovery.check())
        assertEquals(UnlockResult.Wrong, recovery.unlockWithPassphrase("wrong".toCharArray()))
        assertEquals(UnlockResult.Unlocked, recovery.unlockWithPassphrase("correct horse".toCharArray()))
    }

    @Test
    fun `wrong keys are never sealed`() {
        firstStart()
        val code = recovery.newRecoveryKey()
        val sealed = Files.readAllBytes(directory.resolve("a.keys"))
        secrets.stored = KeyWrap.random()
        assertEquals(KeyState.Locked(hasRecoveryKey = true, hasPassphrase = false), recovery.check())
        assertFailsWith<WrongKeyException> { recovery.newRecoveryKey() }
        assertFailsWith<WrongKeyException> { recovery.setPassphrase("pw".toCharArray(), cheap) }
        assertContentEquals(sealed, Files.readAllBytes(directory.resolve("a.keys")))
        assertEquals(UnlockResult.Unlocked, recovery.unlockWithRecoveryKey(code))
    }

    @Test
    fun `a foreign key is never saved`() {
        firstStart()
        val good = secrets.stored
        // A key file that belongs to another database, with codes that are right for that file.
        Files.deleteIfExists(directory.resolve("a.keys"))
        val foreign = KeyWrap.random()
        val code = keys.exportRecoveryKey(foreign)
        keys.protectWithPassphrase(foreign, "pw".toCharArray(), cheap)

        assertEquals(UnlockResult.Wrong, recovery.unlockWithRecoveryKey(code))
        assertContentEquals(good, secrets.stored, "after the recovery key")
        assertEquals(UnlockResult.Wrong, recovery.unlockWithPassphrase("pw".toCharArray()))
        assertContentEquals(good, secrets.stored, "after the passphrase")
    }

    @Test
    fun `no database saves no key`() {
        firstStart()
        val code = recovery.newRecoveryKey()
        Files.delete(databaseFile)
        secrets.stored = null
        assertEquals(UnlockResult.Wrong, recovery.unlockWithRecoveryKey(code))
        assertNull(secrets.stored, "there was nothing to check the key against")
        assertFalse(Files.exists(databaseFile), "checking a key must not create a database")
    }

    @Test
    fun `old key file is set aside`() {
        firstStart()
        recovery.newRecoveryKey()
        recovery.confirmRecoveryKey()
        Files.delete(databaseFile)
        secrets.stored = null
        assertEquals(KeyState.Ready(needsRecoveryKey = true), recovery.check())
        assertTrue(directory.listDirectoryEntries().any { it.name.startsWith("a.keys.old-") })
    }
}
