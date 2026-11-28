package team.elrant.bubbles.model

import org.jxmpp.jid.BareJid
import org.jxmpp.jid.impl.JidCreate
import org.jxmpp.stringprep.XmppStringprepException

/**
 * Identifies one conversation: a chat with a contact, a channel, or a thread.
 *
 * All conversation state (history, unread counts, open windows) is keyed by this, since the JID alone can't say what
 * kind of conversation it is. State that belongs to a person, like avatars and clocks, stays keyed by their JID.
 *
 * @property kind what sort of conversation this is.
 * @property jid the contact for a [Kind.DM], the channel for a [Kind.CHANNEL], and the thread's own channel for a
 *   [Kind.THREAD].
 */
data class ConversationId(val kind: Kind, val jid: BareJid) {
    /** The sorts of conversation. */
    enum class Kind {
        /** A one-to-one chat with a contact. */
        DM,

        /** A channel of a guild. */
        CHANNEL,

        /** A thread: a channel of its own that hangs off a message in a parent channel. */
        THREAD,
    }

    /**
     * The key this conversation is saved under; [parse] reads it back. A [Kind.DM] is saved as its bare JID, as
     * before conversations had kinds, so that history saved by older versions is read as chats with contacts.
     */
    val savedKey: String get() = if (kind == Kind.DM) jid.toString() else "${kind.name.lowercase()}$SEPARATOR$jid"

    companion object {
        /**
         * Separates the kind from the JID in a saved key. A colon can't be part of the local part of a JID, so a key
         * that starts with a kind name and a colon is never a bare JID.
         */
        private const val SEPARATOR = ':'

        /** The chat with [contact]. */
        fun chatWith(contact: BareJid) = ConversationId(Kind.DM, contact)

        /**
         * The conversation saved under [key] as its [savedKey]. A key without a known kind is taken to be a chat with a
         * contact.
         *
         * @throws XmppStringprepException if the JID in [key] is invalid.
         */
        fun parse(key: String): ConversationId {
            val kind = Kind.entries.firstOrNull { it != Kind.DM && key.startsWith("${it.name.lowercase()}$SEPARATOR") }
                ?: return chatWith(JidCreate.bareFrom(key))
            return ConversationId(kind, JidCreate.bareFrom(key.substring(kind.name.length + 1)))
        }
    }
}
