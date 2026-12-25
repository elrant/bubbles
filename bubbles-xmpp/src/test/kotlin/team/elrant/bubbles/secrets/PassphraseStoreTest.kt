package team.elrant.bubbles.secrets

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import team.elrant.bubbles.store.Argon2Cost
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

/** Tests of [PassphraseStore], with cheap key derivation. */
class PassphraseStoreTest : SecretStoreContract() {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("secrets.json")
    private val cheap = Argon2Cost(memoryKib = 64, iterations = 1)
    private val secret = byteArrayOf(1, 2, 3)

    override fun open(): SecretStore = store()

    private fun store(passphrase: String = "correct horse", cost: Argon2Cost = cheap) =
        PassphraseStore.open(file, passphrase.toCharArray(), cost)

    @Test
    fun `reopening uses the stored cost`() {
        store().use { it.put("a", "k", "l", secret) }
        store(cost = Argon2Cost(memoryKib = 128, iterations = 2)).use { assertContentEquals(secret, it.get("a", "k")) }
    }

    @Test
    fun `wrong passphrase is harmless`() {
        store().use { it.put("a", "k", "l", secret) }
        val before = Files.readAllBytes(file)
        assertFailsWith<WrongPassphraseException> { store("wrong") }
        assertContentEquals(before, Files.readAllBytes(file))
        store().use { assertContentEquals(secret, it.get("a", "k")) }
    }

    @Test
    fun `failed write keeps old data`() {
        store().use { it.put("a", "k", "l", secret) }
        val failing = PassphraseStore.open(file, "correct horse".toCharArray()) { _, _ -> throw IOException("no") }
        assertFailsWith<IOException> { failing.put("a", "k", "l", byteArrayOf(9)) }
        store().use { assertContentEquals(secret, it.get("a", "k")) }
    }

    @Test
    fun `unreadable files are kept`() {
        store().use { it.put("a", "k", "l", secret) }
        val good = Files.readString(file)
        val flipped = good.replace(Regex(""""sealed":"(.{20})(.)""")) {
            """"sealed":"${it.groupValues[1]}${if (it.groupValues[2] == "A") "B" else "A"}"""
        }
        for (bad in listOf(good.dropLast(5), flipped, good.replace("\"version\":1", "\"version\":2"))) {
            Files.writeString(file, bad)
            assertFailsWith<UnreadableStoreException> { store() }
            assertContentEquals(bad.encodeToByteArray(), Files.readAllBytes(file))
        }
    }

    @Test
    fun `a closed store can't be read`() {
        val store = store()
        store.close()
        assertFailsWith<IllegalStateException> { store.get("a", "k") }
    }
}
