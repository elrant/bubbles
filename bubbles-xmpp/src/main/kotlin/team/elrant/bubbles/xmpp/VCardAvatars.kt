package team.elrant.bubbles.xmpp

import org.jivesoftware.smack.XMPPConnection
import org.jivesoftware.smack.XMPPException
import org.jivesoftware.smack.packet.StanzaError
import org.jivesoftware.smackx.vcardtemp.VCardManager
import org.jxmpp.jid.BareJid

/**
 * Fetches avatars from XMPP vCards (XEP-0054).
 *
 * @param own the account's JID, for which Smack uses the implicit recipient.
 */
internal class VCardAvatars(private val own: () -> BareJid) {
    /** The vCard manager is available after sign-in. */
    private var vCards: VCardManager? = null

    /** Uses the vCard manager for the logged-in transport. */
    fun bind(conn: XMPPConnection) {
        vCards = VCardManager.getInstanceFor(conn)
    }

    /**
     * The vCard photo for [contact], which may be the account's own JID. Returns `null` before [bind] or when
     * there is no vCard or photo. Blocking. Throws if the request fails.
     */
    fun avatar(contact: BareJid): ByteArray? {
        val manager = vCards ?: return null
        val vCard = try {
            if (contact == own()) {
                manager.loadVCard()
            } else {
                contact.asEntityBareJidIfPossible()?.let { manager.loadVCard(it) }
            }
        } catch (e: XMPPException.XMPPErrorException) {
            if (e.stanzaError.condition != StanzaError.Condition.item_not_found) throw e
            null
        }
        return vCard?.avatar?.takeIf { it.isNotEmpty() }
    }
}
