package team.elrant.bubbles.xmpp

import org.jivesoftware.smack.XMPPConnection
import org.jivesoftware.smack.packet.Presence
import org.jivesoftware.smack.roster.Roster
import org.jivesoftware.smack.roster.RosterListener
import org.jxmpp.jid.BareJid
import org.jxmpp.jid.Jid
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import team.elrant.bubbles.model.Contact

/**
 * Tracks roster entries and turns Smack presence updates into contact snapshots.
 *
 * @param onChanged invoked when an entry or its presence changes.
 */
internal class ContactRoster(private val onChanged: () -> Unit) {
    /** Smack's roster becomes visible after its first reload completes. */
    private var roster: Roster? = null

    /** Starts reporting roster changes and waits for the initial roster. */
    fun load(conn: XMPPConnection) {
        roster = Roster.getInstanceFor(conn).apply {
            addRosterListener(object : RosterListener {
                /** Refreshes the snapshot when contacts are added. */
                override fun entriesAdded(addresses: Collection<Jid>) = onChanged()

                /** Refreshes the snapshot when contact details change. */
                override fun entriesUpdated(addresses: Collection<Jid>) = onChanged()

                /** Refreshes the snapshot when contacts are removed. */
                override fun entriesDeleted(addresses: Collection<Jid>) = onChanged()

                /** Refreshes the snapshot when a contact presence changes. */
                override fun presenceChanged(presence: Presence) = onChanged()
            })
            reloadAndWait()
        }
    }

    /** Returns the best available presence for a contact, if the roster has loaded. */
    fun presenceOf(contact: BareJid): Presence? = roster?.getPresence(contact)

    /** Snapshot of the roster with each contact's current presence; empty before [load]. */
    fun contacts(): List<Contact> {
        val roster = roster ?: return emptyList()
        return roster.entries.map { entry ->
            val presence = roster.getPresence(entry.jid)
            Contact(
                jid = entry.jid,
                name = entry.name,
                groups = entry.groups.map { it.name },
                status = presence.toStatus(),
                personalMessage = presence.status?.takeIf { it.isNotBlank() },
                avatarHash = presence.avatarHash(),
            )
        }
    }

    /**
     * Replaces the roster groups of [contact] with [groups] (empty: no group), keeping its nickname. Blocking.
     * Does nothing if [contact] isn't in the roster or before [load]. Throws if the request fails.
     */
    fun setGroups(contact: BareJid, groups: List<String>) {
        val roster = roster ?: return
        val entry = roster.getEntry(contact)
        if (entry == null) {
            logger.warn("Cannot change the groups of {}: not in the roster", contact)
            return
        }
        // A roster set for an existing item updates it. Unlike createItemAndRequestSubscription, this
        // sends no subscription request.
        roster.createItem(contact, entry.name, groups.toTypedArray())
    }

    /** Keeps the roster log category scoped to this feature. */
    private companion object {
        /** Reports rejected roster changes. */
        val logger: Logger = LoggerFactory.getLogger(ContactRoster::class.java)
    }
}
