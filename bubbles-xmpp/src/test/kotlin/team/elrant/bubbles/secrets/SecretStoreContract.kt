package team.elrant.bubbles.secrets

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertNull

/** What every [SecretStore] must do. Entries are under accounts unique to the run, and removed afterwards. */
abstract class SecretStoreContract {
    private val first = "test-${UUID.randomUUID()}@example.org"
    private val second = "test-${UUID.randomUUID()}@example.org"
    private val opened = lazy { open() }
    private val store get() = opened.value

    /** The store under test. */
    protected abstract fun open(): SecretStore

    @AfterEach
    fun cleanUp() {
        if (!opened.isInitialized()) return
        for (account in listOf(first, second)) {
            for (kind in listOf("password", "other")) store.delete(account, kind)
        }
        store.close()
    }

    private fun put(account: String, kind: String, secret: String) =
        store.put(account, kind, "Bubbles test ($account)", secret.encodeToByteArray())

    private fun assertSecret(expected: String, account: String, kind: String) =
        assertContentEquals(expected.encodeToByteArray(), store.get(account, kind))

    @Test
    fun `stores, replaces and deletes`() {
        assertNull(store.get(first, "password"))
        put(first, "password", "one")
        assertSecret("one", first, "password")
        put(first, "password", "two")
        assertSecret("two", first, "password")
        store.delete(first, "password")
        assertNull(store.get(first, "password"))
        store.delete(first, "password")
    }

    @Test
    fun `keeps secrets byte for byte`() {
        put(first, "password", "a\u0000b é 泡 🫧\u0000")
        assertSecret("a\u0000b é 泡 🫧\u0000", first, "password")
        val bytes = byteArrayOf(0, -1, 0, 127, -128, 0)
        store.put(first, "other", "Bubbles test", bytes)
        assertContentEquals(bytes, store.get(first, "other"))
    }

    @Test
    fun `keeps accounts and kinds apart`() {
        put(first, "password", "a")
        put(first, "other", "b")
        put(second, "password", "c")
        store.delete(first, "other")
        assertSecret("a", first, "password")
        assertSecret("c", second, "password")
        assertNull(store.get(first, "other"))
    }
}
