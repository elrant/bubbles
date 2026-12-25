package team.elrant.bubbles.secrets

import team.elrant.bubbles.store.Os
import java.io.IOException

/**
 * Somewhere to keep small secrets, each found by an account's address and a kind. Calls block, and may wait for the
 * user to unlock the store. Failures are [KeyringException]s.
 */
interface SecretStore : AutoCloseable {
    /** The secret saved for [account] and [kind], or `null` if there is none. */
    fun get(account: String, kind: String): ByteArray?

    /** Saves [secret] for [account] and [kind], replacing any previous one; [label] is what the store shows. */
    fun put(account: String, kind: String, label: String, secret: ByteArray)

    /** Removes the secret saved for [account] and [kind], if any. */
    fun delete(account: String, kind: String)

    override fun close() = Unit
}

/** Why a [SecretStore] call failed. */
enum class SecretFailure {
    /** There is no usable store: no service, no session bus, no keychain. */
    Unavailable,

    /** The user turned down, or did not answer, the store's prompt. */
    Dismissed,

    /** The store is there, but the call did not work. */
    Failed,
}

/** A [SecretStore] can't be used; [failure] says why. */
open class KeyringException(
    message: String,
    cause: Throwable? = null,
    val failure: SecretFailure = SecretFailure.Failed,
) : IOException(message, cause)

/**
 * The secret store of the running system: Windows Credential Manager, the macOS Keychain, or elsewhere the Secret
 * Service. Each is only loaded on its own system. Throws [KeyringException] if it can't be opened.
 */
fun openSystemSecretStore(os: Os = Os.current): SecretStore = when (os) {
    Os.Linux -> Keyring.open()
    Os.Windows -> WindowsCredentialStore(Advapi32Credentials.load())
    Os.MacOs -> MacKeychainStore(SecurityFrameworkKeychain.load())
}
