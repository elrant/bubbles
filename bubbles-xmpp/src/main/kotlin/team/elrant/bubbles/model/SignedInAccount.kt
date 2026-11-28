package team.elrant.bubbles.model

import org.jxmpp.jid.BareJid

/**
 * Details shown for the signed-in account. Each sign-in has a distinct instance so screens can refresh account data.
 *
 * @property username the localpart of the account JID.
 * @property jid the account's bare JID.
 */
class SignedInAccount(val username: String, val jid: BareJid)
