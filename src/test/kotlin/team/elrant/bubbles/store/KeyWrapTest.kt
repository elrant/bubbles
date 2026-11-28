package team.elrant.bubbles.store

import org.junit.jupiter.api.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Tests of [KeyWrap]: sealing keys, passphrase derivation and the written-down recovery key. */
class KeyWrapTest {
    private val key = KeyWrap.random()
    private val cheap = Argon2Cost(memoryKib = 64, iterations = 1)

    @Test
    fun `wrap then unwrap`() {
        val kek = KeyWrap.random()
        assertContentEquals(key, KeyWrap.unwrap(kek, KeyWrap.wrap(kek, key, "recovery"), "recovery"))
    }

    @Test
    fun `wrong kek or blob gives null`() {
        val kek = KeyWrap.random()
        val blob = KeyWrap.wrap(kek, key, "recovery")
        assertNull(KeyWrap.unwrap(KeyWrap.random(), blob, "recovery"))
        assertNull(KeyWrap.unwrap(kek, blob, "passphrase"))
        val altered = blob.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertNull(KeyWrap.unwrap(kek, altered, "recovery"))
        assertNull(KeyWrap.unwrap(kek, blob.copyOf(3), "recovery"))
    }

    @Test
    fun `a nonce makes wraps differ`() {
        val kek = KeyWrap.random()
        assert(!KeyWrap.wrap(kek, key, "recovery").contentEquals(KeyWrap.wrap(kek, key, "recovery")))
    }

    @Test
    fun `recovery text round trips`() {
        val code = KeyWrap.encodeRecoveryKey(key)
        assertEquals(13 * 4 + 12, code.length, "13 groups of 4 and 12 dashes")
        assertContentEquals(key, KeyWrap.decodeRecoveryKey(code))
    }

    @Test
    fun `recovery text is forgiving`() {
        val code = KeyWrap.encodeRecoveryKey(key)
        assertContentEquals(key, KeyWrap.decodeRecoveryKey(code.lowercase().replace('-', ' ')))
        assertContentEquals(key, KeyWrap.decodeRecoveryKey(code.replace("-", "")))
    }

    @Test
    fun `bad recovery text gives null`() {
        val code = KeyWrap.encodeRecoveryKey(key)
        assertNull(KeyWrap.decodeRecoveryKey(""))
        assertNull(KeyWrap.decodeRecoveryKey(code.dropLast(1)))
        assertNull(KeyWrap.decodeRecoveryKey(code + "A"))
        assertNull(KeyWrap.decodeRecoveryKey(code.replaceFirst(code[0], '1')))
    }

    @Test
    fun `padding bits must be zero`() {
        val code = KeyWrap.encodeRecoveryKey(ByteArray(KeyWrap.KEY_BYTES)).replace("-", "")
        assertNotNull(KeyWrap.decodeRecoveryKey(code))
        // The last letter carries 1 data bit and 4 padding bits: 'B' would set the lowest padding bit.
        assertNull(KeyWrap.decodeRecoveryKey(code.dropLast(1) + "B"))
    }

    @Test
    fun `many recovery round trips`() {
        repeat(200) {
            val random = KeyWrap.random()
            assertContentEquals(random, KeyWrap.decodeRecoveryKey(KeyWrap.encodeRecoveryKey(random)))
        }
    }

    @Test
    fun `passphrase and salt matter`() {
        val salt = KeyWrap.random(KeyWrap.SALT_BYTES)
        val first = KeyWrap.deriveKek("correct horse".toCharArray(), salt, cheap)
        assertContentEquals(first, KeyWrap.deriveKek("correct horse".toCharArray(), salt, cheap))
        assert(!first.contentEquals(KeyWrap.deriveKek("correct horsf".toCharArray(), salt, cheap)))
        val otherSalt = KeyWrap.random(KeyWrap.SALT_BYTES)
        assert(!first.contentEquals(KeyWrap.deriveKek("correct horse".toCharArray(), otherSalt, cheap)))
        assertEquals(KeyWrap.KEY_BYTES, first.size)
    }
}
