package team.elrant.bubbles.store

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Tests of [Database]: that the file is encrypted, that only its key opens it, and that the schema is applied. */
class DatabaseTest {
    @TempDir
    lateinit var directory: Path

    private val key = ByteArray(KeyWrap.KEY_BYTES) { it.toByte() }

    @Test
    fun `a new database is encrypted`() {
        val file = directory.resolve("test.db")
        Database.open(file, key).use { database ->
            database.transaction { connection ->
                connection.createStatement().use {
                    it.execute("INSERT INTO messages VALUES ('a@b', 0, NULL, 'secret text', 1, '2026', 0, 0)")
                }
            }
        }
        val bytes = Files.readAllBytes(file)
        // An empty file would pass the checks below without proving anything.
        assertTrue(bytes.size >= MIN_DATABASE_BYTES, "the database file is only ${bytes.size} bytes")
        assertFalse(bytes.copyOf(SQLITE_HEADER.size).contentEquals(SQLITE_HEADER), "file starts with the plain header")
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("secret text"), "plain text found in the file")
    }

    @Test
    fun `the key reopens the database`() {
        val file = directory.resolve("test.db")
        Database.open(file, key).use { database ->
            database.transaction { connection ->
                connection.createStatement().use {
                    it.execute("INSERT INTO messages VALUES ('a@b', 0, 'id1', 'hello', 1, '2026-01-01T00:00', 0, 0)")
                }
            }
        }
        Database.open(file, key).use { database ->
            assertEquals(1, database.queryInt("SELECT count(*) FROM messages WHERE body = 'hello'"))
        }
    }

    @Test
    fun `another key is refused`() {
        val file = directory.resolve("test.db")
        Database.open(file, key).close()
        val other = key.copyOf().also { it[0] = (it[0] + 1).toByte() }
        assertFailsWith<WrongKeyException> { Database.open(file, other) }
        // The failed attempt left the file as it was.
        Database.open(file, key).close()
    }

    @Test
    fun `a newer schema is refused`() {
        val file = directory.resolve("test.db")
        Database.open(file, key).use { database ->
            database.connection.createStatement().use { it.execute("PRAGMA user_version = 999") }
        }
        assertFailsWith<DatabaseException> { Database.open(file, key) }
    }

    @Test
    fun `a failure rolls back`() {
        Database.open(directory.resolve("test.db"), key).use { database ->
            assertFailsWith<DatabaseException> {
                database.transaction { connection ->
                    connection.createStatement().use {
                        it.execute("INSERT INTO messages VALUES ('a@b', 0, NULL, 'x', 1, 't', 0, 0)")
                        it.execute("INSERT INTO messages VALUES ('a@b', 0, NULL, 'duplicate key', 1, 't', 0, 0)")
                    }
                }
            }
            assertEquals(0, database.queryInt("SELECT count(*) FROM messages"))
        }
    }

    @Test
    fun `URI characters in the path`() {
        val file = directory.resolve("odd name ?#%&=.db")
        Database.open(file, key).close()
        assertTrue(Files.size(file) >= MIN_DATABASE_BYTES)
        val names = Files.list(directory).use { paths -> paths.map { it.fileName.toString() }.toList() }
        assertEquals(listOf(file.fileName.toString()), names, "only the named file exists")
        assertFailsWith<WrongKeyException> { Database.open(file, ByteArray(KeyWrap.KEY_BYTES)) }
    }

    @Test
    fun `the key stays out of errors`() {
        val file = directory.resolve("test.db")
        Database.open(file, key).close()
        val other = ByteArray(KeyWrap.KEY_BYTES) { 0x5a }
        val error = assertFailsWith<WrongKeyException> { Database.open(file, other) }
        val messages = generateSequence<Throwable>(error) { it.cause }.joinToString("\n") { it.toString() }
        assertFalse(messages.contains("5a5a5a5a"), "the key is in: $messages")
    }

    @Test
    fun `the file is private`() {
        val file = directory.resolve("test.db")
        Database.open(file, key).close()
        assertContentEquals(
            listOf("OWNER_READ", "OWNER_WRITE"),
            Files.getPosixFilePermissions(file).map { it.name }.sorted(),
        )
    }

    private companion object {
        val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray()

        /** An encrypted database with one table is at least a few pages; 0 means nothing was written. */
        const val MIN_DATABASE_BYTES = 4096
    }
}
