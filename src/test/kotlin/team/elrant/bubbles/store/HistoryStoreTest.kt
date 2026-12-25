package team.elrant.bubbles.store

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import team.elrant.bubbles.model.ChatMessage
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.time.LocalDateTime
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tests of [HistoryStore] against a real encrypted database and the real format of the old history file. */
class HistoryStoreTest {
    @TempDir
    lateinit var directory: Path

    /** Keeps the history tests independent of the system keyring and the XMPP module's test sources. */
    private val secrets = object : DatabaseKeySlot {
        /** The current key, which tests can remove or replace. */
        var stored: ByteArray? = null

        /** Returns the current key without opening the system keyring. */
        override fun get(): ByteArray? = stored

        /** Remembers the key generated for this test's database. */
        override fun put(key: ByteArray) {
            stored = key
        }
    }
    private val time = LocalDateTime.of(2026, 10, 31, 18, 0)
    private var legacyKey: ByteArray? = null

    private fun store(): HistoryStore = HistoryStore(
        account = "me@example.org",
        databaseFile = directory.resolve("data/me.db"),
        keys = DatabaseKeys(directory.resolve("data/me.keys"), secrets),
        legacyFile = directory.resolve("history/me.bin"),
        legacyKey = { legacyKey },
    )

    private fun message(body: String, minute: Long = 0, outgoing: Boolean = false, id: String? = null) =
        ChatMessage(body, outgoing, time.plusMinutes(minute), encrypted = true, read = outgoing, id = id)

    @Test
    fun `no history loads as empty`() {
        assertEquals(emptyMap(), store().load())
    }

    @Test
    fun `saved messages come back`() {
        val history = mapOf(
            "a@example.org" to listOf(message("one", 0, id = "s1"), message("two", 1, outgoing = true)),
            "b@example.org" to listOf(message("hello")),
        )
        store().save(history)
        assertEquals(history, store().load())
    }

    @Test
    fun `saving replaces the old`() {
        val store = store()
        store.save(mapOf("a@example.org" to listOf(message("old"))))
        store.save(mapOf("b@example.org" to listOf(message("new"))))
        assertEquals(mapOf("b@example.org" to listOf(message("new"))), store.load())
    }

    @Test
    fun `failed and pending not saved`() {
        val history = mapOf(
            "a@example.org" to listOf(
                message("sent"),
                message("failed").copy(failed = true),
                message("pending").copy(pending = true),
            ),
        )
        val store = store()
        store.save(history)
        assertEquals(listOf("sent"), store.load()?.get("a@example.org")?.map { it.body })
    }

    @Test
    fun `only the latest are kept`() {
        val many = (0 until HistoryStore.MAX_PER_CONTACT + 5).map { message("m$it", it.toLong()) }
        val store = store()
        store.save(mapOf("a@example.org" to many))
        val loaded = assertNotNull(store.load()?.get("a@example.org"))
        assertEquals(HistoryStore.MAX_PER_CONTACT, loaded.size)
        assertEquals("m5", loaded.first().body)
        assertEquals("m${HistoryStore.MAX_PER_CONTACT + 4}", loaded.last().body)
    }

    @Test
    fun `no plain text on disk`() {
        store().save(mapOf("a@example.org" to listOf(message("a very private sentence"))))
        val bytes = Files.readAllBytes(directory.resolve("data/me.db"))
        assertTrue(bytes.isNotEmpty())
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("a very private sentence"))
    }

    @Test
    fun `a lost key is unreachable`() {
        val store = store()
        store.save(mapOf("a@example.org" to listOf(message("keep me"))))
        val good = secrets.stored
        secrets.stored = null
        assertNull(store().load())
        assertNull(secrets.stored, "no new key was made for the existing database")
        // Nothing was replaced: the key coming back gives the history back.
        secrets.stored = good
        assertEquals("keep me", store().load()?.get("a@example.org")?.single()?.body)
    }

    @Test
    fun `a wrong key changes nothing`() {
        store().save(mapOf("a@example.org" to listOf(message("keep me"))))
        val file = directory.resolve("data/me.db")
        val before = Files.readAllBytes(file)
        val good = secrets.stored
        secrets.stored = KeyWrap.random()
        val wrong = store()
        assertNull(wrong.load())
        wrong.save(mapOf("a@example.org" to listOf(message("overwrite"))))
        assertTrue(before.contentEquals(Files.readAllBytes(file)), "the database file changed")
        secrets.stored = good
        assertEquals("keep me", store().load()?.get("a@example.org")?.single()?.body)
    }

    @Test
    fun `the old file is imported once`() {
        legacyKey = KeyWrap.random()
        val old1 = """{"body":"old one","outgoing":false,"time":"2026-10-31T18:00:00","encrypted":true,"id":"x1"}"""
        val old2 = """{"body":"old two","outgoing":true,"time":"2026-10-31T18:01:00","read":true}"""
        val bad = """{"body":"bad time","outgoing":true,"time":"nonsense"}"""
        writeLegacy(legacyKey!!, """{"conversations":{"a@example.org":[$old1,$old2,$bad]}}""")
        val loaded = assertNotNull(store().load())
        val messages = assertNotNull(loaded["a@example.org"])
        assertEquals(listOf("old one", "old two"), messages.map { it.body })
        assertEquals("x1", messages[0].id)
        assertTrue(messages[0].encrypted)
        assertTrue(messages[1].outgoing && messages[1].read)
        assertFalse(Files.exists(directory.resolve("history/me.bin")))
        assertTrue(Files.exists(directory.resolve("history/me.bin.imported")))
        assertEquals(messages, store().load()?.get("a@example.org"), "the import isn't repeated or lost")
    }

    @Test
    fun `an unreadable old file stays`() {
        legacyKey = KeyWrap.random()
        writeLegacy(legacyKey!!, legacyJson("x"))
        legacyKey = KeyWrap.random()
        assertEquals(emptyMap(), store().load())
        assertTrue(Files.exists(directory.resolve("history/me.bin")), "kept")
        legacyKey = null
        assertEquals(emptyMap(), store().load())
        assertTrue(Files.exists(directory.resolve("history/me.bin")), "kept without a key too")
    }

    @Test
    fun `old file never overwrites`() {
        val store = store()
        store.save(mapOf("a@example.org" to listOf(message("current"))))
        legacyKey = KeyWrap.random()
        writeLegacy(legacyKey!!, legacyJson("stale"))
        assertEquals(listOf("current"), store.load()?.get("a@example.org")?.map { it.body })
    }

    private fun legacyJson(body: String) =
        """{"conversations":{"a@example.org":[{"body":"$body","time":"2026-10-31T18:00:00"}]}}"""

    private fun writeLegacy(key: ByteArray, json: String) {
        val magic = "BUBHST1".toByteArray()
        val nonce = ByteArray(12).also(SecureRandom()::nextBytes)
        val sealed = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(magic)
        }.doFinal(json.toByteArray())
        Files.createDirectories(directory.resolve("history"))
        Files.write(directory.resolve("history/me.bin"), magic + nonce + sealed)
    }
}
