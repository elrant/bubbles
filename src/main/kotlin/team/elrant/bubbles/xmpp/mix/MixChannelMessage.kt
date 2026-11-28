package team.elrant.bubbles.xmpp.mix

import org.jxmpp.jid.BareJid
import java.time.Instant

/**
 * An incoming live message from a MIX channel.
 *
 * Messages are keyed by [stanzaId] (XEP-0359 `<stanza-id/>`) and senders by [occupantId] (XEP-0421 `<occupant-id/>`).
 *
 * @property channel bare JID of the MIX channel.
 * @property stanzaId server-assigned unique stanza identifier from `<stanza-id/>` (XEP-0359).
 * @property occupantId channel-scoped opaque sender identifier from `<occupant-id/>` (XEP-0421).
 * @property body plain-text message body.
 * @property nick sender's display nickname from `<mix><nick/></mix>`; `null` if omitted.
 * @property senderJid sender's bare JID from `<mix><jid/></mix>` when disclosed by the channel; `null` otherwise.
 * @property participantId resourcepart of the message `from` JID (MIX participant id) when present.
 * @property originId client-assigned `<origin-id/>` (XEP-0359) echoed by the channel, useful for matching own echoes.
 * @property timestamp message timestamp from `<delay/>` (XEP-0203) if present, otherwise reception time.
 */
data class MixChannelMessage(
    val channel: BareJid,
    val stanzaId: String,
    val occupantId: String,
    val body: String,
    val nick: String? = null,
    val senderJid: BareJid? = null,
    val participantId: String? = null,
    val originId: String? = null,
    val timestamp: Instant = Instant.now(),
)

/**
 * Confirmation returned when joining a MIX channel via XEP-0405 `<client-join/>`.
 *
 * @property channel bare JID of the joined channel.
 * @property participantJid participant proxy JID assigned by the channel, if returned.
 * @property participantId participant id attribute assigned by the channel, if returned.
 * @property nick confirmed nickname in the channel, if returned.
 * @property subscriptions MIX node URIs confirmed by the server.
 */
data class MixJoinResult(
    val channel: BareJid,
    val participantJid: BareJid?,
    val participantId: String?,
    val nick: String?,
    val subscriptions: Set<String>,
)

/**
 * Outcome of sending a message to a MIX channel.
 *
 * @property sent `true` if the stanza was handed to the XMPP connection without error.
 * @property originId client-generated `<origin-id/>` attached to the outgoing stanza for echo correlation.
 */
data class MixSendResult(val sent: Boolean, val originId: String)
