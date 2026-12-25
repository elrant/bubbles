package team.elrant.bubbles.store

import com.fasterxml.jackson.annotation.JsonProperty
import org.slf4j.LoggerFactory
import team.elrant.bubbles.secrets.Keyring
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** There is a database but no key for it in the keyring; the recovery key or the passphrase must supply it. */
class KeyMissingException(message: String) : IOException(message)

/**
 * Where the database key is kept day to day. Calls block and fail with
 * [team.elrant.bubbles.secrets.KeyringException].
 */
interface SecretStore {
    /** The saved key, or `null` if there is none. */
    fun get(): ByteArray?

    /** Saves [key], replacing any previous one. */
    fun put(key: ByteArray)
}

/**
 * The key of one account's database: 256 random bits, kept in the keyring so that signing in needs no extra step.
 * `<account>.keys` next to the database holds copies of it sealed by [KeyWrap] under a recovery key and/or under an
 * Argon2id passphrase, which is how the data is reached when the keyring is gone (a new machine, a reset keyring).
 *
 * @param keyFile where the sealed copies are kept.
 * @param secrets where the key itself is kept.
 */
class DatabaseKeys(private val keyFile: Path, private val secrets: SecretStore) {
    /** Whether there is a recovery key that the user confirmed having written down. */
    val recoveryConfirmed: Boolean get() = read().recoveryConfirmed == true

    /** Whether a recovery key was ever made. */
    val hasRecoveryKey: Boolean get() = read().recovery != null

    /** Whether the key is also sealed under a passphrase. */
    val hasPassphrase: Boolean get() = read().passphrase != null

    /**
     * The key for the database: the one in the keyring, or, if there is none and the database doesn't exist yet
     * ([databaseExists] is `false`), a new one that is saved there first. A database without its key is never given
     * a new one, since that would lock the old data away; this throws [KeyMissingException].
     */
    @Synchronized
    fun obtain(databaseExists: Boolean): ByteArray {
        val found = secrets.get()?.takeIf { it.size == KeyWrap.KEY_BYTES }
        return when {
            found != null -> {
                found
            }

            databaseExists -> {
                throw KeyMissingException("The keyring has no key for the existing database; use the recovery key")
            }

            else -> {
                // Copies in a key file left from an earlier database seal another key. They are kept, not reused.
                setAsideKeyFile()
                KeyWrap.random().also(secrets::put)
            }
        }
    }

    /**
     * Makes a new recovery key for [key], replacing the previous one, and returns it as the text the user writes
     * down. This is the only time it exists in readable form.
     */
    fun exportRecoveryKey(key: ByteArray): String {
        val recovery = KeyWrap.random()
        update { it.copy(recovery = KeyWrap.wrap(recovery, key, RECOVERY).encode(), recoveryConfirmed = false) }
        return KeyWrap.encodeRecoveryKey(recovery)
    }

    /** Records that the user has written down the current recovery key. */
    fun confirmRecoveryKey() = update { it.copy(recoveryConfirmed = it.recovery != null) }

    /**
     * The database key behind [recoveryCode], saved to the keyring again; `null` if the code is malformed or wrong,
     * no recovery key was ever made, or [opens] says that the key doesn't open the database.
     */
    fun recover(recoveryCode: String, opens: (ByteArray) -> Boolean): ByteArray? {
        val recovery = KeyWrap.decodeRecoveryKey(recoveryCode)
        val sealed = read().recovery?.decode()
        return if (recovery == null || sealed == null) null else unwrapAndRestore(recovery, sealed, RECOVERY, opens)
    }

    /** Seals [key] under [passphrase], so that [unlockWithPassphrase] can return it. Slow by design (Argon2id). */
    fun protectWithPassphrase(key: ByteArray, passphrase: CharArray, cost: Argon2Cost = Argon2Cost()) {
        val salt = KeyWrap.random(KeyWrap.SALT_BYTES)
        val kek = KeyWrap.deriveKek(passphrase, salt, cost)
        val sealed = KeyWrap.wrap(kek, key, PASSPHRASE).encode()
        update { it.copy(passphrase = SealedPassphrase(salt.encode(), cost.memoryKib, cost.iterations, sealed)) }
    }

    /**
     * The database key behind [passphrase], saved to the keyring again; `null` if the passphrase is wrong, none was
     * set, or [opens] says that the key doesn't open the database.
     */
    fun unlockWithPassphrase(passphrase: CharArray, opens: (ByteArray) -> Boolean): ByteArray? {
        val sealed = read().passphrase?.open() ?: return null
        val kek = KeyWrap.deriveKek(passphrase, sealed.salt, sealed.cost)
        return unwrapAndRestore(kek, sealed.wrapped, PASSPHRASE, opens)
    }

    /**
     * The key in [wrapped] under [kek], put back into the keyring; `null` if [kek] is wrong or the key fails [opens].
     * The key file can belong to another database, and saving its key unchecked would replace a good one.
     */
    private fun unwrapAndRestore(
        kek: ByteArray,
        wrapped: ByteArray,
        purpose: String,
        opens: (ByteArray) -> Boolean,
    ): ByteArray? = KeyWrap.unwrap(kek, wrapped, purpose)?.takeIf(opens)?.also(secrets::put)

    /** What the key file says; empty if it doesn't exist or can't be read, which just means nothing is set up. */
    private fun read(): KeyFile {
        if (!Files.exists(keyFile)) return KeyFile()
        return try {
            MAPPER.readValue(Files.readAllBytes(keyFile), KeyFile::class.java)
        } catch (e: IOException) {
            logger.warn("Could not read {}: {}", keyFile, e.message)
            KeyFile()
        } catch (e: JacksonException) {
            logger.warn("Could not parse {}: {}", keyFile, e.message)
            KeyFile()
        }
    }

    /** Renames an existing key file, so that new copies don't mix with ones that seal another key. */
    private fun setAsideKeyFile() {
        if (!Files.exists(keyFile)) return
        val aside = keyFile.resolveSibling("${keyFile.fileName}.old-${System.currentTimeMillis()}")
        Files.move(keyFile, aside)
        logger.warn("Kept the unused key file {} as {}", keyFile, aside)
    }

    /** Applies [change] to the key file and writes it back, atomically. */
    @Synchronized
    private fun update(change: (KeyFile) -> KeyFile) {
        // A key file that exists but can't be read is not replaced, or the copies it holds would be lost.
        if (Files.exists(keyFile)) {
            try {
                MAPPER.readValue(Files.readAllBytes(keyFile), KeyFile::class.java)
            } catch (e: JacksonException) {
                throw IOException("$keyFile is unreadable; not replacing it: ${e.message}", e)
            }
        }
        val updated = change(read())
        Files.createDirectories(keyFile.parent)
        val temporary = keyFile.resolveSibling("${keyFile.fileName}.tmp")
        Files.write(temporary, MAPPER.writeValueAsBytes(updated))
        try {
            Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"))
        } catch (e: UnsupportedOperationException) {
            logger.warn("Cannot restrict the permissions of {}: {}", temporary, e.message)
        }
        Files.move(temporary, keyFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /** On-disk format of the key file. Nullable fields because Jackson doesn't know Kotlin's defaults. */
    private data class KeyFile(
        @param:JsonProperty("recovery") val recovery: String? = null,
        @param:JsonProperty("passphrase") val passphrase: SealedPassphrase? = null,
        @param:JsonProperty("recoveryConfirmed") val recoveryConfirmed: Boolean? = null,
    )

    /** A key sealed under a passphrase, with what is needed to derive the wrapping key again. */
    private data class SealedPassphrase(
        @param:JsonProperty("salt") val salt: String?,
        @param:JsonProperty("memoryKib") val memoryKib: Int?,
        @param:JsonProperty("iterations") val iterations: Int?,
        @param:JsonProperty("wrapped") val wrapped: String?,
    )

    /** [this] with its fields decoded, or `null` if any is missing or malformed. */
    private fun SealedPassphrase.open(): OpenedPassphrase? = salt?.decode()?.let { saltBytes ->
        wrapped?.decode()?.let { wrappedBytes ->
            if (memoryKib == null || iterations == null) {
                null
            } else {
                OpenedPassphrase(saltBytes, Argon2Cost(memoryKib, iterations), wrappedBytes)
            }
        }
    }

    /** [SealedPassphrase] in a form that can be used to unwrap the key. */
    private class OpenedPassphrase(val salt: ByteArray, val cost: Argon2Cost, val wrapped: ByteArray)

    companion object {
        private val logger = LoggerFactory.getLogger(DatabaseKeys::class.java)
        private val MAPPER = JsonMapper.builder().build()
        private val shared = ConcurrentHashMap<Path, DatabaseKeys>()
        private const val RECOVERY = "recovery"
        private const val PASSPHRASE = "passphrase"
        private const val KEY_KIND = "database-key"

        private fun ByteArray.encode(): String = Base64.getEncoder().encodeToString(this)

        private fun String.decode(): ByteArray? = try {
            Base64.getDecoder().decode(this)
        } catch (_: IllegalArgumentException) {
            null
        }

        /**
         * The keys of [account], kept in the system keyring and in `<account>.keys` under [directory]. The same
         * instance each time, so that parts of the app starting together can't each make a key of their own.
         */
        fun forAccount(account: String, directory: Path): DatabaseKeys = shared.computeIfAbsent(
            directory.resolve("$account.keys"),
        ) { DatabaseKeys(it, KeyringSecrets(account)) }

        /** [SecretStore] on the Secret Service keyring, opened for each call. */
        private class KeyringSecrets(private val account: String) : SecretStore {
            override fun get(): ByteArray? = Keyring.open().use { it.get(account, KEY_KIND) }

            override fun put(key: ByteArray) =
                Keyring.open().use { it.put(account, KEY_KIND, "Bubbles database key ($account)", key) }
        }
    }
}
