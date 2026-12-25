package team.elrant.bubbles.store

import com.fasterxml.jackson.annotation.JsonProperty
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import team.elrant.bubbles.model.ChatMessage
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.GeneralSecurityException
import java.time.DateTimeException
import java.time.LocalDateTime
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Reads the message history file of older versions, `history/<account>.bin`: JSON sealed with AES-256-GCM under a key
 * that was kept in the keyring. Only for the one-time import into the database; nothing writes this format any more.
 *
 * @param file the old history file.
 */
internal class LegacyHistory(private val file: Path) {
    /**
     * The messages in [file] by contact address, oldest first, decrypted with [key]. Throws [IOException] if the file
     * can't be read or [key] doesn't open it, so the caller can leave the file alone and try again later.
     */
    fun read(key: ByteArray): Map<String, List<ChatMessage>> = try {
        MAPPER.readValue(decrypt(Files.readAllBytes(file), key), SavedHistory::class.java).toHistory()
    } catch (e: JacksonException) {
        throw IOException("Cannot parse $file: ${e.message}", e)
    }

    /** The JSON inside [data], the content of the file. */
    private fun decrypt(data: ByteArray, key: ByteArray): ByteArray {
        val offset = MAGIC.size + NONCE_BYTES
        if (data.size <= offset || !data.copyOf(MAGIC.size).contentEquals(MAGIC)) {
            throw IOException("$file is not a history file")
        }
        return try {
            cipher(key, data.copyOfRange(MAGIC.size, offset)).doFinal(data, offset, data.size - offset)
        } catch (e: GeneralSecurityException) {
            throw IOException("Cannot decrypt $file: ${e.message}", e)
        }
    }

    /** On-disk format of the decrypted history. Nullable fields because Jackson doesn't know Kotlin's defaults. */
    private data class SavedHistory(
        @param:JsonProperty("conversations") val conversations: Map<String, List<SavedMessage>>?,
    ) {
        /** These conversations as messages; entries that can't be read are skipped. */
        fun toHistory(): Map<String, List<ChatMessage>> =
            conversations.orEmpty().mapValues { (_, messages) -> messages.mapNotNull(SavedMessage::toMessage) }
    }

    /** One message in [SavedHistory]; the time is stored as ISO-8601 text. */
    private data class SavedMessage(
        @param:JsonProperty("body") val body: String?,
        @param:JsonProperty("outgoing") val outgoing: Boolean?,
        @param:JsonProperty("time") val time: String?,
        @param:JsonProperty("encrypted") val encrypted: Boolean?,
        @param:JsonProperty("read") val read: Boolean?,
        @param:JsonProperty("id") val id: String?,
    ) {
        /** This message, or `null` if its text or time is missing or invalid. */
        fun toMessage(): ChatMessage? {
            val parsed = try {
                time?.let(LocalDateTime::parse)
            } catch (e: DateTimeException) {
                logger.warn("Skipping a saved message with the bad time “{}”: {}", time, e.message)
                null
            }
            return if (body == null || parsed == null) {
                null
            } else {
                ChatMessage(body, outgoing ?: false, parsed, encrypted ?: false, read = read ?: false, id = id)
            }
        }
    }

    private companion object {
        val logger: Logger = LoggerFactory.getLogger(LegacyHistory::class.java)
        val MAPPER: JsonMapper = JsonMapper.builder().build()
        val MAGIC = "BUBHST1".toByteArray()
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128

        fun cipher(key: ByteArray, nonce: ByteArray): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            updateAAD(MAGIC)
        }
    }
}
