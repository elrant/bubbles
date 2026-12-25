package team.elrant.bubbles.secrets

import com.fasterxml.jackson.annotation.JsonProperty
import team.elrant.bubbles.store.AppDirectories
import team.elrant.bubbles.store.Argon2Cost
import team.elrant.bubbles.store.KeyWrap
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Base64

/** The passphrase does not open the store. */
class WrongPassphraseException : KeyringException("Wrong passphrase")

/** The store's file is damaged or from a newer version. It is left as it is. */
class UnreadableStoreException(file: Path, reason: String, cause: Throwable? = null) :
    KeyringException("Can't read $file, which is left untouched: $reason", cause)

/**
 * Secrets in one file, sealed under an Argon2id key derived from a passphrase, for systems with no secret store of
 * their own. The file keeps the salt and cost it was made with, and a checksum that tells damage apart from a wrong
 * passphrase. It is rewritten atomically. [close] forgets the key.
 */
class PassphraseStore private constructor(
    private val file: Path,
    private val key: ByteArray,
    private val replace: (Path, Path) -> Unit,
) : SecretStore {
    private var closed = false

    @Synchronized
    override fun get(account: String, kind: String): ByteArray? = locked(file) {
        entries()[name(account, kind)]?.let(Base64.getDecoder()::decode)
    }

    /** [label] is not kept: nothing shows the contents of the file. */
    @Synchronized
    override fun put(account: String, kind: String, label: String, secret: ByteArray) {
        change { it + (name(account, kind) to Base64.getEncoder().encodeToString(secret)) }
    }

    @Synchronized
    override fun delete(account: String, kind: String) {
        change { it - name(account, kind) }
    }

    @Synchronized
    override fun close() {
        key.fill(0)
        closed = true
    }

    private fun change(transform: (Map<String, String>) -> Map<String, String>) {
        locked(file) {
            val before = entries()
            val after = transform(before)
            if (after != before) {
                val header = read(file)
                write(file, header.memoryKib, header.iterations, header.salt, seal(key, after), replace)
            }
        }
    }

    private fun entries(): Map<String, String> {
        check(!closed) { "The passphrase store is closed" }
        return unseal(file, key, read(file)) ?: throw UnreadableStoreException(file, "its key has changed")
    }

    private fun name(account: String, kind: String) = "$kind/$account"

    /** On-disk format. Nullable fields because Jackson doesn't know Kotlin's defaults. */
    private data class StoredFile(
        @param:JsonProperty("version") val version: Int?,
        @param:JsonProperty("memoryKib") val memoryKib: Int?,
        @param:JsonProperty("iterations") val iterations: Int?,
        @param:JsonProperty("salt") val salt: String?,
        @param:JsonProperty("sealed") val sealed: String?,
        @param:JsonProperty("checksum") val checksum: String?,
    )

    /** A [StoredFile] that has been checked. */
    private class Contents(val memoryKib: Int, val iterations: Int, val salt: String, val sealed: String)

    companion object {
        private const val VERSION = 1
        private const val PURPOSE = "passphrase-store"
        private const val DAMAGED = "it is damaged"

        /** A file asking for more memory than this is taken to be damaged, rather than run the process out of it. */
        private const val MAX_MEMORY_KIB = 1024 * 1024
        private const val MAX_ITERATIONS = 100
        private val MAPPER = JsonMapper.builder().build()

        /** Where the app keeps the store. */
        fun defaultFile(): Path = AppDirectories.current.data.resolve("secrets.json")

        /**
         * Opens the store in [file] with [passphrase], or makes a new one there, with [cost], if there is none.
         * The caller keeps and should wipe [passphrase]. Blocking and slow by design.
         *
         * @param file where the store is or will be.
         * @param passphrase what the store is sealed under.
         * @param cost the Argon2id cost of a new store; an existing one keeps its own.
         * @param replace moves the newly written file over the old one; tests make it fail.
         */
        fun open(
            file: Path,
            passphrase: CharArray,
            cost: Argon2Cost = Argon2Cost(),
            replace: (Path, Path) -> Unit = ::moveOver,
        ): PassphraseStore = locked(file) {
            val key = if (Files.exists(file)) {
                val contents = read(file)
                val salt = decode(file, contents.salt)
                val derived = KeyWrap.deriveKek(passphrase, salt, Argon2Cost(contents.memoryKib, contents.iterations))
                derived.takeIf { unseal(file, it, contents) != null } ?: throw WrongPassphraseException()
            } else {
                val salt = KeyWrap.random(KeyWrap.SALT_BYTES)
                KeyWrap.deriveKek(passphrase, salt, cost).also {
                    val encoded = Base64.getEncoder().encodeToString(salt)
                    write(file, cost.memoryKib, cost.iterations, encoded, seal(it, emptyMap()), replace)
                }
            }
            PassphraseStore(file, key, replace)
        }

        /** Runs [block] while no other store, in this process or another, is using [file]. */
        private fun <T> locked(file: Path, block: () -> T): T = synchronized(PassphraseStore::class.java) {
            AppDirectories.createPrivate(file.toAbsolutePath().parent)
            val lockFile = file.resolveSibling("${file.fileName}.lock")
            FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
                channel.lock().use { block() }
            }
        }

        private fun moveOver(from: Path, to: Path) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }

        private fun checksum(memoryKib: Int, iterations: Int, salt: String, sealed: String): String {
            val text = "$VERSION|$memoryKib|$iterations|$salt|$sealed"
            val digest = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray())
            return Base64.getEncoder().encodeToString(digest)
        }

        private fun read(file: Path): Contents {
            val stored = parse(file)
            if (stored.version != VERSION) throw UnreadableStoreException(file, "unknown version ${stored.version}")
            val memoryKib = stored.memoryKib?.takeIf { it in 1..MAX_MEMORY_KIB }
            val iterations = stored.iterations?.takeIf { it in 1..MAX_ITERATIONS }
            val salt = stored.salt
            val sealed = stored.sealed
            val intact = memoryKib != null &&
                iterations != null &&
                salt != null &&
                sealed != null &&
                stored.checksum == checksum(memoryKib, iterations, salt, sealed)
            if (!intact) throw UnreadableStoreException(file, DAMAGED)
            return Contents(memoryKib, iterations, salt, sealed)
        }

        private fun parse(file: Path): StoredFile = try {
            MAPPER.readValue(Files.readAllBytes(file), StoredFile::class.java)
        } catch (e: JacksonException) {
            throw UnreadableStoreException(file, "it is not a secrets file", e)
        }

        private fun decode(file: Path, text: String): ByteArray = try {
            Base64.getDecoder().decode(text)
        } catch (e: IllegalArgumentException) {
            throw UnreadableStoreException(file, DAMAGED, e)
        }

        private fun seal(key: ByteArray, entries: Map<String, String>): String =
            Base64.getEncoder().encodeToString(KeyWrap.wrap(key, MAPPER.writeValueAsBytes(entries), PURPOSE))

        /** The entries of [contents], or `null` if [key] does not open them. */
        private fun unseal(file: Path, key: ByteArray, contents: Contents): Map<String, String>? {
            val plain = KeyWrap.unwrap(key, decode(file, contents.sealed), PURPOSE) ?: return null
            return try {
                MAPPER.readTree(plain).properties().associate { (name, value) -> name to value.asString() }
            } catch (e: JacksonException) {
                throw UnreadableStoreException(file, DAMAGED, e)
            } finally {
                plain.fill(0)
            }
        }

        private fun write(
            file: Path,
            memoryKib: Int,
            iterations: Int,
            salt: String,
            sealed: String,
            replace: (Path, Path) -> Unit,
        ) {
            val sum = checksum(memoryKib, iterations, salt, sealed)
            val stored = StoredFile(VERSION, memoryKib, iterations, salt, sealed, sum)
            // createTempFile makes the file readable by the user only, where the file system can say so.
            val temporary = Files.createTempFile(file.toAbsolutePath().parent, "secrets", ".tmp")
            try {
                Files.write(temporary, MAPPER.writeValueAsBytes(stored))
                replace(temporary, file)
            } catch (e: IOException) {
                Files.deleteIfExists(temporary)
                throw e
            }
        }
    }
}
