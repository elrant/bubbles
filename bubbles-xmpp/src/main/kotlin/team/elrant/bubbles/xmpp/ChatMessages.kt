package team.elrant.bubbles.xmpp

import org.jivesoftware.smack.SmackException
import org.jivesoftware.smack.XMPPConnection
import org.jivesoftware.smack.XMPPException
import org.jivesoftware.smack.chat2.ChatManager
import org.jivesoftware.smack.packet.Message
import org.jivesoftware.smackx.chat_markers.element.ChatMarkersElements
import org.jivesoftware.smackx.omemo.exceptions.CryptoFailedException
import org.jivesoftware.smackx.omemo.exceptions.UndecidedOmemoIdentityException
import org.jivesoftware.smackx.pubsub.PubSubException
import org.jxmpp.jid.BareJid
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import team.elrant.bubbles.model.ChatMessage
import java.io.IOException

/**
 * Sends direct chat messages and receives plain chat messages on this device.
 *
 * @param connection the current transport, or `null` before sign-in.
 * @param omemo encrypts messages for contacts that support it.
 * @param onMessage delivers incoming plain messages.
 */
internal class ChatMessages(
    private val connection: () -> XMPPConnection?,
    private val omemo: OmemoEncryption,
    private val onMessage: (from: BareJid, message: ChatMessage) -> Unit,
) {
    /** Retains the Smack chat manager that owns the incoming listener. */
    private var chat: ChatManager? = null

    /** Listens for plain chat on the logged-in transport. */
    fun listen(conn: XMPPConnection) {
        chat = ChatManager.getInstanceFor(conn).also { manager ->
            manager.addIncomingListener { from, message, _ ->
                // An encrypted message may carry a plain-text hint body, which must not be shown as the message.
                if (message.isOmemo()) {
                    return@addIncomingListener
                }
                val body = message.body ?: return@addIncomingListener
                logger.info("Received message from {}: {}", from, body)
                val received =
                    ChatMessage(body, outgoing = false, id = message.stanzaId, markable = message.isMarkable())
                onMessage(from, received)
            }
        }
    }

    /**
     * Sends [message] to [contact] (user@service.name). Blocking. Failures are logged, not thrown.
     *
     * With [encrypt], the message is OMEMO-encrypted if OMEMO is running and [contact] supports it; otherwise it is
     * sent as plain text, which the result reports along with the stanza id it went out under.
     */
    fun sendMessage(contact: BareJid, message: String, encrypt: Boolean): SendReport {
        val entity = contact.asEntityBareJidIfPossible()
        val conn = connection()
        if (entity == null || conn == null) {
            logger.error("Cannot chat with {}: not a user JID or not connected", contact)
            return SendReport(SendResult.Failed)
        }
        return try {
            val sent = if (encrypt) omemo.encryptIfSupported(contact, message) else null
            if (sent != null) {
                if (sent.isMissingRecipients) {
                    logger.warn("Not encrypted for all devices of {}: {}", contact, sent.skippedDevices)
                }
                val stanza = sent.buildMessage(
                    conn.stanzaFactory.buildMessageStanza()
                        .addExtension(ChatMarkersElements.MarkableExtension.INSTANCE),
                    entity,
                )
                conn.sendStanza(stanza)
                SendReport(SendResult.Encrypted, stanza.stanzaId)
            } else {
                // Built here rather than through the chat manager, to learn the stanza id.
                val stanza = conn.stanzaFactory.buildMessageStanza()
                    .ofType(Message.Type.chat)
                    .to(entity)
                    .setBody(message)
                    .addExtension(ChatMarkersElements.MarkableExtension.INSTANCE)
                    .build()
                conn.sendStanza(stanza)
                SendReport(SendResult.Plain, stanza.stanzaId)
            }
        } catch (e: SmackException) {
            sendFailed(contact, "connection problem", e)
        } catch (e: XMPPException) {
            sendFailed(contact, "server refused it", e)
        } catch (e: UndecidedOmemoIdentityException) {
            sendFailed(contact, "undecided OMEMO identities ${e.undecidedDevices}", e)
        } catch (e: CryptoFailedException) {
            sendFailed(contact, "encryption failed", e)
        } catch (e: PubSubException.NotALeafNodeException) {
            sendFailed(contact, "OMEMO devices couldn't be looked up", e)
        } catch (e: IOException) {
            sendFailed(contact, "I/O error", e)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            sendFailed(contact, "interrupted", e)
        }
    }

    /** Logs that a message to [contact] wasn't sent, for [reason], and reports the failure. */
    private fun sendFailed(contact: BareJid, reason: String, cause: Exception): SendReport {
        logger.error("Could not send a message to {}: {}: {}", contact, reason, cause.message)
        return SendReport(SendResult.Failed)
    }

    /** Keeps chat diagnostics scoped to this feature. */
    private companion object {
        /** Records sends and incoming plain messages. */
        val logger: Logger = LoggerFactory.getLogger(ChatMessages::class.java)
    }
}

/** What became of a message passed to [ConnectedUser.sendMessage]. */
enum class SendResult {
    /** Sent OMEMO-encrypted. */
    Encrypted,

    /** Sent as plain text. */
    Plain,

    /** Not sent. */
    Failed,
}

/**
 * The outcome of [ConnectedUser.sendMessage].
 *
 * @property result what became of the message.
 * @property id the stanza id it was sent under; `null` if it wasn't sent.
 */
data class SendReport(val result: SendResult, val id: String? = null)
