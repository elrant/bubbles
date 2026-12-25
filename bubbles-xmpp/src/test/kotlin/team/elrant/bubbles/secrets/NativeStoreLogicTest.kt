package team.elrant.bubbles.secrets

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Credential Manager in memory, answering as Windows does. */
private class FakeCredentials(var error: Int? = null) : CredentialApi {
    val items = mutableMapOf<String, ByteArray>()

    private fun fail() {
        error?.let { throw NativeCallException(it) }
    }

    override fun read(target: String): ByteArray {
        fail()
        return items[target] ?: throw NativeCallException(WindowsCredentialStore.ERROR_NOT_FOUND)
    }

    override fun write(target: String, user: String, comment: String, secret: ByteArray) {
        fail()
        items[target] = secret.copyOf()
    }

    override fun delete(target: String) {
        fail()
        items.remove(target) ?: throw NativeCallException(WindowsCredentialStore.ERROR_NOT_FOUND)
    }
}

/** The Keychain in memory, answering as macOS does. */
private class FakeKeychain(var error: Int? = null) : KeychainApi {
    private val items = mutableMapOf<Pair<String, String>, ByteArray>()

    private fun existing(key: Pair<String, String>): ByteArray {
        error?.let { throw NativeCallException(it) }
        return items[key] ?: throw NativeCallException(MacKeychainStore.ITEM_NOT_FOUND)
    }

    override fun find(service: String, account: String): ByteArray = existing(service to account)

    override fun add(service: String, account: String, label: String, secret: ByteArray) {
        error?.let { throw NativeCallException(it) }
        if (service to account in items) throw NativeCallException(MacKeychainStore.DUPLICATE_ITEM)
        items[service to account] = secret.copyOf()
    }

    override fun update(service: String, account: String, label: String, secret: ByteArray) {
        existing(service to account)
        items[service to account] = secret.copyOf()
    }

    override fun delete(service: String, account: String) {
        existing(service to account)
        items.remove(service to account)
    }
}

/** The contract against the Windows store's own logic. */
class WindowsStoreLogicTest : SecretStoreContract() {
    override fun open(): SecretStore = WindowsCredentialStore(FakeCredentials())

    @Test
    fun `oversized secrets are refused`() {
        val api = FakeCredentials()
        val secret = ByteArray(WindowsCredentialStore.MAX_SECRET_BYTES + 1)
        assertFailsWith<KeyringException> { WindowsCredentialStore(api).put("a", "k", "l", secret) }
        assertTrue(api.items.isEmpty())
    }

    @Test
    fun `errors say why`() {
        val store = WindowsCredentialStore(FakeCredentials(WindowsCredentialStore.ERROR_NO_SUCH_LOGON_SESSION))
        assertEquals(SecretFailure.Unavailable, assertFailsWith<KeyringException> { store.get("a", "k") }.failure)
    }
}

/** The contract against the macOS store's own logic. */
class MacStoreLogicTest : SecretStoreContract() {
    override fun open(): SecretStore = MacKeychainStore(FakeKeychain())

    @Test
    fun `errors say why`() {
        val expected = mapOf(
            MacKeychainStore.USER_CANCELED to SecretFailure.Dismissed,
            MacKeychainStore.NO_DEFAULT_KEYCHAIN to SecretFailure.Unavailable,
            -1 to SecretFailure.Failed,
        )
        for ((status, failure) in expected) {
            val store = MacKeychainStore(FakeKeychain(status))
            assertEquals(failure, assertFailsWith<KeyringException> { store.get("a", "k") }.failure)
        }
    }
}
