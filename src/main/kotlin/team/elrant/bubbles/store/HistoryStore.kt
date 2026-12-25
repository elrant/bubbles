package team.elrant.bubbles.store

import org.slf4j.LoggerFactory
import team.elrant.bubbles.model.ChatMessage
import team.elrant.bubbles.secrets.KeyringException
import team.elrant.bubbles.secrets.openSystemSecretStore
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.SQLException
import java.time.DateTimeException
import java.time.LocalDateTime

/**
 * Keeps the message history of one account in its encrypted [Database], so conversations survive a restart.
 *
 * This is the only copy of messages that travelled OMEMO-encrypted: the server archive holds ciphertext that can't be
 * decrypted a second time. Messages that failed or are still being sent are not saved, and only the latest
 * [MAX_PER_CONTACT] of each conversation are kept.
 *
 * The first [load] imports the history file of older versions (`history/<account>.bin`) and renames it to
 * `<account>.bin.imported`, which can be deleted once the history is seen to be intact.
 *
 * Problems are logged and otherwise ignored: history is then simply not remembered. A database that can't be opened is
 * never replaced.
 *
 * @param account the account's address, `name@server`.
 * @param databaseFile where the database is kept.
 * @param keys the database key.
 * @param legacyFile where older versions kept the history.
 * @param legacyKey the key that sealed [legacyFile]; `null` if it is no longer in the keyring.
 */
class HistoryStore(
    private val account: String,
    private val databaseFile: Path = dataDirectory().resolve("$account.db"),
    private val keys: DatabaseKeys = DatabaseKeys.forAccount(account, dataDirectory()),
    private val legacyFile: Path = configFile("history").resolve("$account.bin"),
    private val legacyKey: () -> ByteArray? = { legacyKeyFromKeyring(account) },
) {
    private var key: ByteArray? = null

    /**
     * The saved history by contact address, oldest message first; empty if there is none. `null` if it exists but
     * can't be reached right now (keyring locked, wrong key, I/O error), in which case it must not be overwritten.
     * Blocking; may wait for the user to unlock the keyring.
     */
    @Synchronized
    fun load(): Map<String, List<ChatMessage>>? = guarded("read") {
        open().use { database ->
            importLegacy(database)
            database.connection.readAll()
        }
    }

    /**
     * Replaces the saved history with [history], by contact address. Blocking; may wait for the user to unlock the
     * keyring.
     */
    @Synchronized
    fun save(history: Map<String, List<ChatMessage>>) {
        guarded("write") { open().use { database -> database.transaction { it.replaceAll(history) } } }
    }

    /** Runs [block]; if the database can't be reached, logs it as failing to [what] the history and returns `null`. */
    private fun <T> guarded(what: String, block: () -> T): T? = try {
        block()
    } catch (e: KeyringException) {
        unreachable(what, e)
    } catch (e: KeyMissingException) {
        withheld(what, e)
    } catch (e: WrongKeyException) {
        withheld(what, e)
    } catch (e: IOException) {
        unreachable(what, e)
    } catch (e: SQLException) {
        unreachable(what, e)
    }

    /** Logs that the history can't be reached for now, and returns the `null` that says so. */
    private fun unreachable(what: String, cause: Exception): Nothing? {
        logger.warn("Could not {} the message history of {}: {}", what, account, cause.message)
        return null
    }

    /** Logs that the history exists but can't be opened with the key at hand, so it is left alone. */
    private fun withheld(what: String, cause: Exception): Nothing? {
        logger.error("Could not {} the message history of {}, leaving it untouched: {}", what, account, cause.message)
        return null
    }

    /** The database, with its key taken from the keyring on first use and then remembered. */
    private fun open(): Database {
        val sealing = key ?: keys.obtain(Files.exists(databaseFile)).also { key = it }
        return Database.open(databaseFile, sealing)
    }

    /** Moves the history of older versions into [database], once. A file that can't be read yet is kept for later. */
    private fun importLegacy(database: Database) {
        if (!Files.exists(legacyFile)) return
        val old = readLegacy() ?: return
        // Whatever the database already holds is newer, so the old file only fills in an empty database.
        if (database.queryInt("SELECT count(*) FROM messages") == 0) database.transaction { it.replaceAll(old) }
        val imported = legacyFile.resolveSibling("${legacyFile.fileName}.imported")
        Files.move(legacyFile, imported)
        logger.info("Imported the old message history of {}; the old file is now {}", account, imported)
    }

    /** The messages in the old history file; `null` (and a log line) if its key is gone or it can't be read. */
    private fun readLegacy(): Map<String, List<ChatMessage>>? {
        val sealing = legacyKey()
        if (sealing == null) {
            logger.warn("The key of the old history {} is not in the keyring; not importing it", legacyFile)
            return null
        }
        return try {
            LegacyHistory(legacyFile).read(sealing)
        } catch (e: IOException) {
            logger.warn("Could not import the old history {}: {}", legacyFile, e.message)
            null
        }
    }

    /** Every saved message by contact, in the order they were saved. */
    private fun Connection.readAll(): Map<String, List<ChatMessage>> {
        val history = LinkedHashMap<String, MutableList<ChatMessage>>()
        createStatement().use { statement ->
            statement.executeQuery(
                "SELECT contact, seq, stanza_id, body, outgoing, time, encrypted, read " +
                    "FROM messages ORDER BY contact, seq",
            ).use { rows ->
                while (rows.next()) {
                    val time = try {
                        LocalDateTime.parse(rows.getString(COLUMN_TIME))
                    } catch (e: DateTimeException) {
                        logger.warn("Skipping a saved message with the bad time: {}", e.message)
                        continue
                    }
                    history.getOrPut(rows.getString(COLUMN_CONTACT)) { mutableListOf() }.add(
                        ChatMessage(
                            body = rows.getString(COLUMN_BODY),
                            outgoing = rows.getBoolean(COLUMN_OUTGOING),
                            time = time,
                            encrypted = rows.getBoolean(COLUMN_ENCRYPTED),
                            read = rows.getBoolean(COLUMN_READ),
                            id = rows.getString(COLUMN_ID),
                        ),
                    )
                }
            }
        }
        return history
    }

    /** Makes the saved messages those of [history]: the latest sent or received ones of each conversation. */
    private fun Connection.replaceAll(history: Map<String, List<ChatMessage>>) {
        createStatement().use { it.execute("DELETE FROM messages") }
        prepareStatement(
            "INSERT INTO messages (contact, seq, stanza_id, body, outgoing, time, encrypted, read) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
        ).use { insert ->
            for ((contact, messages) in history) {
                val kept = messages.filter { !it.failed && !it.pending }.takeLast(MAX_PER_CONTACT)
                for ((seq, message) in kept.withIndex()) {
                    insert.setString(COLUMN_CONTACT, contact)
                    insert.setInt(COLUMN_SEQ, seq)
                    insert.setString(COLUMN_ID, message.id)
                    insert.setString(COLUMN_BODY, message.body)
                    insert.setBoolean(COLUMN_OUTGOING, message.outgoing)
                    insert.setString(COLUMN_TIME, message.time.toString())
                    insert.setBoolean(COLUMN_ENCRYPTED, message.encrypted)
                    insert.setBoolean(COLUMN_READ, message.read)
                    insert.executeUpdate()
                }
            }
        }
    }

    companion object {
        /** How many messages of one conversation are kept. */
        const val MAX_PER_CONTACT = 1000

        private val logger = LoggerFactory.getLogger(HistoryStore::class.java)
        private const val LEGACY_KEY_KIND = "history-key"

        // Positions in the messages table's columns, as selected and inserted (the same order in both).
        private const val COLUMN_CONTACT = 1
        private const val COLUMN_SEQ = 2
        private const val COLUMN_ID = 3
        private const val COLUMN_BODY = 4
        private const val COLUMN_OUTGOING = 5
        private const val COLUMN_TIME = 6
        private const val COLUMN_ENCRYPTED = 7
        private const val COLUMN_READ = 8

        /** The key that sealed the old history file, if the keyring still has it. */
        private fun legacyKeyFromKeyring(account: String): ByteArray? =
            openSystemSecretStore().use { it.get(account, LEGACY_KEY_KIND) }
    }
}
