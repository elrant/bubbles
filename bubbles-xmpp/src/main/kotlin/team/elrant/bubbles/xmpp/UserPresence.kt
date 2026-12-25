package team.elrant.bubbles.xmpp

import org.jivesoftware.smack.SmackException
import org.jivesoftware.smack.XMPPConnection
import org.jivesoftware.smack.XMPPException
import org.jivesoftware.smack.packet.Presence
import org.jivesoftware.smack.packet.StandardExtensionElement
import org.jivesoftware.smackx.time.EntityTimeManager
import org.jxmpp.jid.BareJid
import org.slf4j.LoggerFactory
import team.elrant.bubbles.model.Status
import java.time.ZoneOffset

/**
 * Publishes account presence and queries contact clocks at the resource selected by the roster.
 *
 * @param connection the current transport, including while login is in progress.
 * @param roster supplies the best presence for each contact once it has loaded.
 */
internal class UserPresence(private val connection: () -> XMPPConnection?, private val roster: ContactRoster) {
    /** What [setPresence] last published, to publish again on a new session. */
    @Volatile
    private var chosen: Pair<Status, String>? = null

    /**
     * Broadcasts our presence. Blocking. [Status.Offline] is sent as plain available, since it
     * isn't selectable.
     *
     * @param status presence to broadcast.
     * @param personalMessage presence status text; blank sends none.
     */
    fun setPresence(status: Status, personalMessage: String) {
        chosen = status to personalMessage
        val conn = connection() ?: return
        val presence = conn.stanzaFactory.buildPresenceStanza()
            .ofType(Presence.Type.available)
            .setMode(
                when (status) {
                    Status.Busy -> Presence.Mode.dnd
                    Status.Away -> Presence.Mode.away
                    Status.Available, Status.Offline -> Presence.Mode.available
                },
            )
        if (personalMessage.isNotBlank()) presence.setStatus(personalMessage)
        conn.sendStanza(presence.build())
    }

    /** Publishes the last chosen presence again, if one was chosen. Blocking. */
    fun restore() {
        chosen?.let { (status, personalMessage) -> setPresence(status, personalMessage) }
    }

    /**
     * The UTC offset of [contact]'s clock (XEP-0202), asked of their most available device; `null` if they are offline
     * or the request fails. Blocking.
     */
    fun localOffset(contact: BareJid): ZoneOffset? {
        val conn = connection()
        val presence = roster.presenceOf(contact)?.takeIf { it.isAvailable }
        if (conn == null || presence == null) return null
        return try {
            EntityTimeManager.getInstanceFor(conn).getTime(presence.from)?.zonedDateTime?.offset
        } catch (e: SmackException) {
            logger.debug("{} doesn't tell their local time: {}", contact, e.message)
            null
        } catch (e: XMPPException) {
            logger.debug("{} refused to tell their local time: {}", contact, e.message)
            null
        }
    }

    /** Keeps clock query diagnostics with presence handling. */
    private companion object {
        /** Records clock queries that contacts cannot answer. */
        val logger = LoggerFactory.getLogger(UserPresence::class.java)
    }
}

/** Maps a contact's presence to a [Status]; extended away (`xa`) counts as [Status.Away]. */
internal fun Presence.toStatus(): Status = when {
    !isAvailable -> Status.Offline
    mode == Presence.Mode.dnd -> Status.Busy
    mode == Presence.Mode.away || mode == Presence.Mode.xa -> Status.Away
    else -> Status.Available
}

/**
 * The vCard photo hash advertised in this presence (XEP-0153): `""` if the contact has no photo,
 * `null` if the presence doesn't say. Unavailable presences and clients without XEP-0153 don't
 * say, which must not be mistaken for a changed photo.
 */
internal fun Presence.avatarHash(): String? {
    val update = getExtensionElement("x", "vcard-temp:x:update") as? StandardExtensionElement
    val photo = update?.getFirstElement("photo") ?: return null
    return photo.text.orEmpty().trim()
}
