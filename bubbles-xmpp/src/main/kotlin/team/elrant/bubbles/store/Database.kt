package team.elrant.bubbles.store

import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException

/** The database can't be used: it is newer than this version of Bubbles, or SQLite reported an error. */
open class DatabaseException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The key doesn't open the database file, which means it is the wrong key or the file is damaged. */
class WrongKeyException(message: String, cause: Throwable? = null) : DatabaseException(message, cause)

/**
 * One SQLCipher database file, encrypted with a raw 256-bit key (so no password derivation is needed; the key is
 * random). One instance is one connection. [query], [update] and [transaction] take turns, so threads can share an
 * instance; code that uses [connection] directly must do so inside [transaction].
 *
 * The schema is versioned with SQLite's `user_version`; [open] applies the missing steps of [MIGRATIONS].
 *
 * @property connection the open JDBC connection; for statements that need no transaction.
 */
class Database private constructor(val connection: Connection) : AutoCloseable {
    /** Runs [block] in a transaction: committed if it returns, rolled back if it throws. */
    @Synchronized
    fun <T> transaction(block: (Connection) -> T): T {
        connection.autoCommit = false
        var committed = false
        try {
            val result = block(connection)
            connection.commit()
            committed = true
            return result
        } catch (e: SQLException) {
            throw failure(e)
        } finally {
            if (!committed) connection.rollback()
            connection.autoCommit = true
        }
    }

    /** The rows [sql] selects with [parameters] bound to its `?`s, each turned into a value by [read]. */
    @Synchronized
    fun <T> query(sql: String, vararg parameters: Any, read: (ResultSet) -> T): List<T> = try {
        connection.prepareStatement(sql).use { statement ->
            bind(statement, parameters)
            statement.executeQuery().use { rows ->
                val found = ArrayList<T>()
                while (rows.next()) found.add(read(rows))
                found
            }
        }
    } catch (e: SQLException) {
        throw failure(e)
    }

    /** Runs the statement [sql] with [parameters] bound to its `?`s and returns the number of rows it changed. */
    @Synchronized
    fun update(sql: String, vararg parameters: Any): Int = try {
        connection.prepareStatement(sql).use { statement ->
            bind(statement, parameters)
            statement.executeUpdate()
        }
    } catch (e: SQLException) {
        throw failure(e)
    }

    /** The first column of the first row of [sql], an integer query such as a `count(*)` or `PRAGMA user_version`. */
    @Synchronized
    fun queryInt(sql: String): Int = connection.createStatement().use { statement ->
        statement.executeQuery(sql).use { rows ->
            rows.next()
            rows.getInt(1)
        }
    }

    override fun close() {
        try {
            connection.close()
        } catch (e: SQLException) {
            logger.debug("Could not close the database: {}", e.message)
        }
    }

    companion object {
        private val logger = LoggerFactory.getLogger(Database::class.java)

        /**
         * Held while a database is opened, so that two callers opening a new file don't both try to create the tables.
         */
        private val OPEN_LOCK = Any()

        /** SQLITE_NOTADB: what SQLCipher reports when the key doesn't match. */
        private const val NOT_A_DATABASE = 26

        /**
         * Schema steps; the database is at version `n` once the first `n` have run. Only ever append: a step that has
         * shipped must not change.
         */
        private val MIGRATIONS: List<List<String>> = listOf(
            listOf(
                listOf(
                    "CREATE TABLE messages (",
                    "contact TEXT NOT NULL,",
                    "seq INTEGER NOT NULL,",
                    "stanza_id TEXT,",
                    "body TEXT NOT NULL,",
                    "outgoing INTEGER NOT NULL,",
                    "time TEXT NOT NULL,",
                    "encrypted INTEGER NOT NULL,",
                    "read INTEGER NOT NULL,",
                    "PRIMARY KEY (contact, seq)",
                    ") WITHOUT ROWID",
                ).joinToString(" "),
            ),
            // OMEMO key material and trust, as kept by SqlOmemoStore. Dates are epoch milliseconds, keys are
            // libsignal's own serialization.
            listOf(
                "CREATE TABLE omemo_own_device (own_jid TEXT NOT NULL, own_device INTEGER NOT NULL, " +
                    "identity_key_pair BLOB, last_signed_prekey_renewal INTEGER, " +
                    "PRIMARY KEY (own_jid, own_device)) WITHOUT ROWID",
                "CREATE TABLE omemo_prekey (own_jid TEXT NOT NULL, own_device INTEGER NOT NULL, " +
                    "signed INTEGER NOT NULL, key_id INTEGER NOT NULL, data BLOB NOT NULL, " +
                    "PRIMARY KEY (own_jid, own_device, signed, key_id)) WITHOUT ROWID",
                "CREATE TABLE omemo_peer_device (own_jid TEXT NOT NULL, own_device INTEGER NOT NULL, " +
                    "peer_jid TEXT NOT NULL, peer_device INTEGER NOT NULL, identity_key BLOB, session BLOB, " +
                    "message_counter INTEGER NOT NULL DEFAULT 0, last_message_received INTEGER, " +
                    "last_device_id_publication INTEGER, " +
                    "PRIMARY KEY (own_jid, own_device, peer_jid, peer_device)) WITHOUT ROWID",
                "CREATE TABLE omemo_device_list (own_jid TEXT NOT NULL, own_device INTEGER NOT NULL, " +
                    "peer_jid TEXT NOT NULL, active TEXT NOT NULL, inactive TEXT NOT NULL, " +
                    "PRIMARY KEY (own_jid, own_device, peer_jid)) WITHOUT ROWID",
                "CREATE TABLE omemo_trust (device_jid TEXT NOT NULL, device_id INTEGER NOT NULL, " +
                    "fingerprint TEXT NOT NULL, state TEXT NOT NULL, " +
                    "PRIMARY KEY (device_jid, device_id)) WITHOUT ROWID",
            ),
        )

        /**
         * Opens [file] with [key], creating it and applying the schema if needed. Throws [WrongKeyException] if [key]
         * doesn't fit an existing file, and [DatabaseException] for any other failure.
         */
        fun open(file: Path, key: ByteArray): Database = synchronized(OPEN_LOCK) {
            AppDirectories.createPrivate(file.parent)
            val database = Database(connect(file, key))
            try {
                database.migrate()
                restrict(file)
            } catch (e: IOException) {
                database.close()
                throw e
            } catch (e: SQLException) {
                database.close()
                throw failure(e)
            }
            database
        }

        /**
         * Connects with the cipher and key as parameters of a `file:` URI, which SQLite3 Multiple Ciphers reads when it
         * opens the file. The `file:` prefix matters: without it the driver takes the parameters for part of the file
         * name, and silently creates a different, unencrypted file for every key. The URL is not part of any error
         * message the driver produces (tests check this).
         */
        private fun connect(file: Path, key: ByteArray): Connection = try {
            val path = file.toUri().rawPath
            DriverManager.getConnection("jdbc:sqlite:file:$path?cipher=sqlcipher&legacy=4&hexkey=${key.toHex()}")
        } catch (e: SQLException) {
            throw failure(e)
        }

        /** [e] as the exception callers handle. */
        private fun failure(e: SQLException): DatabaseException = if (e.errorCode == NOT_A_DATABASE) {
            WrongKeyException("The key doesn't open the database", e)
        } else {
            DatabaseException("Database error: ${e.message}", e)
        }

        private fun Database.migrate() {
            // The first statement that reads the file is where a wrong key shows up.
            val current = queryInt("PRAGMA user_version")
            if (current > MIGRATIONS.size) {
                throw DatabaseException("The database is from a newer Bubbles (schema $current)")
            }
            for (version in current until MIGRATIONS.size) {
                logger.info("Updating the database to schema {}", version + 1)
                transaction { connection ->
                    connection.createStatement().use { statement ->
                        MIGRATIONS[version].forEach(statement::execute)
                        statement.execute("PRAGMA user_version = ${version + 1}")
                    }
                }
            }
        }

        private fun bind(statement: PreparedStatement, parameters: Array<out Any>) {
            for ((index, value) in parameters.withIndex()) statement.setObject(index + 1, value)
        }

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

        /** Best-effort `chmod 600`; file systems without POSIX permissions are skipped. */
        private fun restrict(file: Path) {
            try {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
            } catch (e: UnsupportedOperationException) {
                logger.warn("Cannot restrict the permissions of {}: {}", file, e.message)
            }
        }
    }
}
