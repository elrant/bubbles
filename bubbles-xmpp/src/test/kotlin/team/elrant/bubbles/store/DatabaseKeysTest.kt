package team.elrant.bubbles.store

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** A [DatabaseKeySlot] in memory, standing in for the keyring. */
class FakeSecrets(var stored: ByteArray? = null) : DatabaseKeySlot {
    override fun get(): ByteArray? = stored

    override fun put(key: ByteArray) {
        stored = key
    }
}

/** Tests of [DatabaseKeys]: creating the key, and getting it back through the recovery key or a passphrase. */
class DatabaseKeysTest {
    @TempDir
    lateinit var directory: Path

    private val secrets = FakeSecrets()
    private val cheap = Argon2Cost(memoryKib = 64, iterations = 1)
    private val keys by lazy { DatabaseKeys(directory.resolve("a.keys"), secrets) }

    @Test
    fun `first start makes a key`() {
        val key = keys.obtain(databaseExists = false)
        assertEquals(KeyWrap.KEY_BYTES, key.size)
        assertContentEquals(key, secrets.stored)
        assertContentEquals(key, keys.obtain(databaseExists = true))
    }

    @Test
    fun `a database needs its key`() {
        assertFailsWith<KeyMissingException> { keys.obtain(databaseExists = true) }
        assertNull(secrets.stored)
    }

    @Test
    fun `a wrong-sized key is unusable`() {
        secrets.stored = ByteArray(5)
        assertFailsWith<KeyMissingException> { keys.obtain(databaseExists = true) }
    }

    @Test
    fun `recovery key restores the key`() {
        val key = keys.obtain(databaseExists = false)
        val code = keys.exportRecoveryKey(key)
        secrets.stored = null
        assertContentEquals(key, keys.recover(code))
        assertContentEquals(key, secrets.stored, "the recovered key goes back into the keyring")
    }

    @Test
    fun `a wrong recovery key fails`() {
        val key = keys.obtain(databaseExists = false)
        keys.exportRecoveryKey(key)
        secrets.stored = null
        assertNull(keys.recover(KeyWrap.encodeRecoveryKey(KeyWrap.random())))
        assertNull(keys.recover("not a key"))
        assertNull(secrets.stored)
    }

    @Test
    fun `no recovery key gives null`() {
        val code = KeyWrap.encodeRecoveryKey(KeyWrap.random())
        assertNull(DatabaseKeys(directory.resolve("none.keys"), secrets).recover(code))
    }

    @Test
    fun `a new recovery key replaces`() {
        val key = keys.obtain(databaseExists = false)
        val old = keys.exportRecoveryKey(key)
        val new = keys.exportRecoveryKey(key)
        secrets.stored = null
        assertNull(keys.recover(old))
        assertContentEquals(key, keys.recover(new))
    }

    @Test
    fun `passphrase restores the key`() {
        val key = keys.obtain(databaseExists = false)
        keys.protectWithPassphrase(key, "correct horse".toCharArray(), cheap)
        secrets.stored = null
        assertNull(keys.unlockWithPassphrase("wrong".toCharArray()))
        assertNull(secrets.stored)
        assertContentEquals(key, keys.unlockWithPassphrase("correct horse".toCharArray()))
        assertContentEquals(key, secrets.stored)
    }

    @Test
    fun `both ways work together`() {
        val key = keys.obtain(databaseExists = false)
        val code = keys.exportRecoveryKey(key)
        keys.protectWithPassphrase(key, "pw".toCharArray(), cheap)
        assertContentEquals(key, keys.recover(code))
        assertContentEquals(key, keys.unlockWithPassphrase("pw".toCharArray()))
    }

    @Test
    fun `unset passphrase gives null`() {
        val key = keys.obtain(databaseExists = false)
        keys.exportRecoveryKey(key)
        assertNull(keys.unlockWithPassphrase("anything".toCharArray()), "no passphrase was set")
    }

    @Test
    fun `the key file is private`() {
        val key = keys.obtain(databaseExists = false)
        keys.exportRecoveryKey(key)
        keys.protectWithPassphrase(key, "pw".toCharArray(), cheap)
        val file = directory.resolve("a.keys")
        assertEquals(setOf("OWNER_READ", "OWNER_WRITE"), Files.getPosixFilePermissions(file).map { it.name }.toSet())
        val text = Files.readString(file)
        assertEquals(false, text.contains(java.util.Base64.getEncoder().encodeToString(key)))
    }

    @Test
    fun `unreadable key file is kept`() {
        val key = keys.obtain(databaseExists = false)
        val file = directory.resolve("a.keys")
        Files.writeString(file, "this is not json")
        assertFailsWith<IOException> { keys.exportRecoveryKey(key) }
        assertEquals("this is not json", Files.readString(file))
        assertNotNull(secrets.stored)
    }
}
