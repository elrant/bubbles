package team.elrant.bubbles.xmpp.mix

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.jivesoftware.smack.SmackException
import org.jivesoftware.smack.StanzaListener
import org.jivesoftware.smack.XMPPConnection
import org.jivesoftware.smack.XMPPException
import org.jivesoftware.smack.filter.AndFilter
import org.jivesoftware.smack.filter.ExtensionElementFilter
import org.jivesoftware.smack.filter.MessageTypeFilter
import org.jivesoftware.smack.filter.StanzaFilter
import org.jivesoftware.smack.packet.IQ
import org.jivesoftware.smack.packet.Message
import org.jivesoftware.smack.packet.MessageBuilder
import org.jivesoftware.smackx.delay.packet.DelayInformation
import org.jivesoftware.smackx.sid.element.OriginIdElement
import org.jivesoftware.smackx.sid.element.StanzaIdElement
import org.jxmpp.jid.BareJid
import org.slf4j.LoggerFactory
import team.elrant.bubbles.xmpp.isOmemo
import java.time.Instant

/**
 * Sends and receives live messages over MIX (XEP-0369) and joins/leaves channels via MIX-PAM (XEP-0405).
 *
 * Call [attach] once a Smack [XMPPConnection] is logged in, and [detach] on disconnect. Incoming channel messages are
 * emitted on [messages] from Smack's listener thread.
 *
 * Assumptions:
 * - Incoming MIX messages must carry both `<stanza-id/>` (XEP-0359) and `<occupant-id/>` (XEP-0421); stanzas missing
 *   either identifier are logged and ignored so downstream callers can rely on non-null keys.
 * - When multiple `<stanza-id/>` extensions are present, the one whose `by` attribute matches the channel bare JID is
 *   preferred, falling back to the first non-blank `<stanza-id/>`.
 * - Outgoing messages attach `<origin-id/>` (XEP-0359) so callers can correlate echoed channel messages.
 */
class MixChannelMessages {
    private val incoming = MutableSharedFlow<MixChannelMessage>(extraBufferCapacity = BUFFER_CAPACITY)

    /** Hot stream of incoming MIX channel messages parsed from the attached connection. */
    val messages: SharedFlow<MixChannelMessage> = incoming.asSharedFlow()

    @Volatile
    private var connection: XMPPConnection? = null

    private val listener = StanzaListener { stanza ->
        val message = stanza as? Message ?: return@StanzaListener
        val parsed = parseIncoming(message) ?: return@StanzaListener
        if (!incoming.tryEmit(parsed)) {
            logger.warn("Dropped MIX message {} from {}: subscriber buffer full", parsed.stanzaId, parsed.channel)
        }
    }

    init {
        MixProviders.register()
    }

    /**
     * Registers MIX providers and starts listening for incoming MIX groupchat messages on [conn]. If previously
     * attached to another connection, detaches from it first.
     */
    fun attach(conn: XMPPConnection) {
        detach()
        MixProviders.register()
        connection = conn
        conn.addAsyncStanzaListener(listener, INCOMING_FILTER)
        logger.info("Attached MIX channel message listener")
    }

    /** Stops listening for incoming MIX messages on the currently attached connection, if any. */
    fun detach() {
        val current = connection
        connection = null
        current?.removeAsyncStanzaListener(listener)
    }

    /**
     * Joins [channel] through the user's server using XEP-0405 `<client-join/>`. Blocking.
     *
     * @param channel bare JID of the MIX channel to join.
     * @param nick optional nickname to request in the channel.
     * @param nodes MIX pubsub nodes to subscribe to; defaults to [MixNodes.MESSAGES].
     * @return confirmed join details, or `null` if not attached or the server rejected/failed the request.
     */
    fun joinChannel(
        channel: BareJid,
        nick: String? = null,
        nodes: Set<String> = setOf(MixNodes.MESSAGES),
    ): MixJoinResult? {
        val conn = connection ?: return null
        val iq = MixClientJoinIq(
            channel = channel,
            join = MixJoinElement(subscriptions = nodes, nick = nick),
        ).apply { type = IQ.Type.set }
        return try {
            val response = conn.sendIqRequestAndWaitForResponse<IQ>(iq)
            val result = response as? MixClientJoinIq
            val join = result?.join
            MixJoinResult(
                channel = result?.channel ?: channel,
                participantJid = join?.jid,
                participantId = join?.id,
                nick = join?.nick ?: nick,
                subscriptions = join?.subscriptions ?: nodes,
            )
        } catch (e: SmackException) {
            logger.warn("Could not join MIX channel {}: {}", channel, e.message)
            null
        } catch (e: XMPPException.XMPPErrorException) {
            logger.warn("Server rejected MIX join for {}: {}", channel, e.message)
            null
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            logger.warn("Interrupted while joining MIX channel {}: {}", channel, e.message)
            null
        }
    }

    /**
     * Leaves [channel] through the user's server using XEP-0405 `<client-leave/>`. Blocking.
     *
     * @param channel bare JID of the MIX channel to leave.
     * @return `true` if the server confirmed the leave, `false` if not attached or the request failed.
     */
    fun leaveChannel(channel: BareJid): Boolean {
        val conn = connection ?: return false
        val iq = MixClientLeaveIq(channel = channel).apply { type = IQ.Type.set }
        return try {
            conn.sendIqRequestAndWaitForResponse<IQ>(iq)
            true
        } catch (e: SmackException) {
            logger.warn("Could not leave MIX channel {}: {}", channel, e.message)
            false
        } catch (e: XMPPException.XMPPErrorException) {
            logger.warn("Server rejected MIX leave for {}: {}", channel, e.message)
            false
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            logger.warn("Interrupted while leaving MIX channel {}: {}", channel, e.message)
            false
        }
    }

    /**
     * Sends a plain-text [body] to [channel]'s bare JID as a `groupchat` message with an `<origin-id/>`. Blocking.
     *
     * @param channel bare JID of the target MIX channel.
     * @param body message text to send.
     * @return a [MixSendResult] indicating whether the stanza was sent and the attached `<origin-id/>`.
     */
    fun sendMessage(channel: BareJid, body: String): MixSendResult {
        val origin = OriginIdElement()
        val conn = connection
        if (conn == null) {
            logger.warn("Cannot send MIX message to {}: not attached to a connection", channel)
            return MixSendResult(sent = false, originId = origin.id)
        }
        val stanza = buildOutgoingMessage(conn.stanzaFactory.buildMessageStanza(), channel, body, origin)
        return try {
            conn.sendStanza(stanza)
            MixSendResult(sent = true, originId = origin.id)
        } catch (e: SmackException) {
            logger.warn("Could not send MIX message to {}: {}", channel, e.message)
            MixSendResult(sent = false, originId = origin.id)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            logger.warn("Interrupted while sending MIX message to {}: {}", channel, e.message)
            MixSendResult(sent = false, originId = origin.id)
        }
    }

    /** Constants and pure stanza helpers for [MixChannelMessages]. */
    companion object {
        private const val BUFFER_CAPACITY: Int = 64

        private val logger = LoggerFactory.getLogger(MixChannelMessages::class.java)

        /** Matches incoming groupchat messages carrying a `<mix xmlns="urn:xmpp:mix:core:1"/>` extension. */
        val INCOMING_FILTER: StanzaFilter = AndFilter(
            MessageTypeFilter.GROUPCHAT,
            ExtensionElementFilter(MixMessageElement::class.java),
        )

        /** Builds an outgoing MIX channel `groupchat` stanza addressed to [channel]'s bare JID. */
        internal fun buildOutgoingMessage(
            builder: MessageBuilder,
            channel: BareJid,
            body: String,
            originId: OriginIdElement = OriginIdElement(),
        ): Message = builder
            .ofType(Message.Type.groupchat)
            .to(channel)
            .setBody(body)
            .addExtension(originId)
            .build()

        /**
         * Extracts a [MixChannelMessage] from an incoming Smack [message], or `null` if it is not a usable live MIX
         * message (wrong type, OMEMO payload, missing body, or missing `<mix/>`, `<stanza-id/>`, or `<occupant-id/>`).
         */
        internal fun parseIncoming(message: Message): MixChannelMessage? {
            val mix = MixMessageElement.from(message)
            val channel = message.from?.asBareJid()
            val body = message.body
            val validShape = message.type == Message.Type.groupchat &&
                mix != null &&
                channel != null &&
                body != null &&
                !message.isOmemo()
            if (!validShape) return null

            val stanzaId = selectStanzaId(message, channel)
            val occupantId = OccupantIdElement.from(message)?.id?.takeIf { it.isNotBlank() }
            return if (stanzaId == null || occupantId == null) {
                logger.warn(
                    "Ignoring MIX message from {} missing required ids (stanzaId={}, occupantId={})",
                    channel,
                    stanzaId != null,
                    occupantId != null,
                )
                null
            } else {
                val timestamp = DelayInformation.from(message)?.stamp?.toInstant() ?: Instant.now()
                MixChannelMessage(
                    channel = channel,
                    stanzaId = stanzaId,
                    occupantId = occupantId,
                    body = body,
                    nick = mix.nick,
                    senderJid = mix.jid,
                    participantId = message.from?.resourceOrNull?.toString(),
                    originId = OriginIdElement.getOriginId(message)?.id,
                    timestamp = timestamp,
                )
            }
        }

        /**
         * Selects the XEP-0359 `<stanza-id/>` for [channel], preferring the entry whose `by` attribute matches
         * [channel] and falling back to the first non-blank `<stanza-id/>`.
         */
        private fun selectStanzaId(message: Message, channel: BareJid): String? {
            val ids = message.getExtensions(StanzaIdElement::class.java)
            val channelStr = channel.toString()
            val byChannel = ids.firstOrNull { it.by == channelStr && !it.id.isNullOrBlank() }
            return (byChannel ?: ids.firstOrNull { !it.id.isNullOrBlank() })?.id
        }
    }
}
