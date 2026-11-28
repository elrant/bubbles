package team.elrant.bubbles.store

import java.nio.file.Files

/** The encrypted database of an account, `data/<account>.db`: message history and OMEMO state. */
object AccountDatabase {
    /**
     * Opens the database of [account], creating it (and its key in the keyring) on the first start. Blocking; may wait
     * for the user to unlock the keyring. Throws [java.io.IOException]s: [KeyMissingException] if the database exists
     * but its key is gone, [WrongKeyException] if the key doesn't fit, and the keyring's and [DatabaseException]s.
     */
    fun open(account: String): Database {
        val file = dataDirectory().resolve("$account.db")
        val key = DatabaseKeys.forAccount(account, dataDirectory()).obtain(Files.exists(file))
        return Database.open(file, key)
    }
}
