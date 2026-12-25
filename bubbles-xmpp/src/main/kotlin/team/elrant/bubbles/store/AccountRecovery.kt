package team.elrant.bubbles.store

import java.nio.file.Files
import java.nio.file.Path

/** What opening an account's database needs from the user. */
sealed interface KeyState {
    /**
     * The database can be opened.
     *
     * @property needsRecoveryKey no recovery key has been confirmed yet, so losing the keyring would lose the data.
     */
    data class Ready(val needsRecoveryKey: Boolean) : KeyState

    /**
     * There is a database, but the keyring has no key that opens it. If both properties are `false` nothing can
     * open it.
     *
     * @property hasRecoveryKey a recovery key was made for it.
     * @property hasPassphrase a passphrase was set for it.
     */
    data class Locked(val hasRecoveryKey: Boolean, val hasPassphrase: Boolean) : KeyState
}

/** How an attempt to unlock went. */
enum class UnlockResult {
    /** The key is back in the keyring and opens the database. */
    Unlocked,

    /** The text is not a recovery key at all, most likely a typo. */
    Malformed,

    /** A recovery key or passphrase that doesn't open this database. */
    Wrong,
}

/**
 * The recovery key and passphrase of one account's database. Every call blocks, may wait for the user to unlock the
 * keyring, and throws [java.io.IOException] or [team.elrant.bubbles.secrets.KeyringException] on failure. None of
 * them replaces or deletes a database.
 *
 * @param databaseFile the account's database.
 * @param keys its keys.
 */
class AccountRecovery(private val databaseFile: Path, private val keys: DatabaseKeys) {
    /** Where the account stands. On the first start this makes the database key. Call before signing in. */
    fun check(): KeyState = try {
        openingKey()
        KeyState.Ready(needsRecoveryKey = !keys.recoveryConfirmed)
    } catch (_: KeyMissingException) {
        locked()
    } catch (_: WrongKeyException) {
        locked()
    }

    /**
     * A new recovery key to show to the user. It replaces the previous one, and counts only after
     * [confirmRecoveryKey].
     */
    fun newRecoveryKey(): String = keys.exportRecoveryKey(openingKey())

    /** Records that the user has written down the key from [newRecoveryKey]. */
    fun confirmRecoveryKey() = keys.confirmRecoveryKey()

    /** Lets [passphrase] unlock the database, replacing any earlier passphrase. Slow by design. */
    fun setPassphrase(passphrase: CharArray, cost: Argon2Cost = Argon2Cost()) =
        keys.protectWithPassphrase(openingKey(), passphrase, cost)

    /** Unlocks with the recovery key as the user typed it. */
    fun unlockWithRecoveryKey(code: String): UnlockResult =
        if (KeyWrap.decodeRecoveryKey(code) == null) UnlockResult.Malformed else result(keys.recover(code, ::opens))

    /** Unlocks with the passphrase. Slow by design. */
    fun unlockWithPassphrase(passphrase: CharArray): UnlockResult =
        result(keys.unlockWithPassphrase(passphrase, ::opens))

    /**
     * The key, checked against the database if there is one, so that a wrong key from the keyring is never sealed
     * over a good copy.
     */
    private fun openingKey(): ByteArray {
        val exists = Files.exists(databaseFile)
        val key = keys.obtain(exists)
        if (exists) Database.open(databaseFile, key).close()
        return key
    }

    /** What could open a database that the keyring can't. */
    private fun locked() = KeyState.Locked(keys.hasRecoveryKey, keys.hasPassphrase)

    /** Whether [key] opens the database. Without a database there is nothing to check it against, so it doesn't. */
    private fun opens(key: ByteArray): Boolean = try {
        val exists = Files.exists(databaseFile)
        if (exists) Database.open(databaseFile, key).close()
        exists
    } catch (_: WrongKeyException) {
        false
    }

    /** The outcome of an unlock that returned [key], which is only there if it opened the database and was saved. */
    private fun result(key: ByteArray?): UnlockResult = if (key == null) UnlockResult.Wrong else UnlockResult.Unlocked

    /** Finds the files of an account. */
    companion object {
        /** The recovery of [account], on the same files and keyring entry as [AccountDatabase]. */
        fun forAccount(account: String): AccountRecovery = AccountRecovery(
            dataDirectory().resolve("$account.db"),
            DatabaseKeys.forAccount(account, dataDirectory()),
        )
    }
}
