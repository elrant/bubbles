package team.elrant.bubbles

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.jxmpp.jid.BareJid
import team.elrant.bubbles.xmpp.ConnectedUser
import java.time.ZoneOffset

/**
 * The UTC offsets of contacts' clocks (XEP-0202), so their local time can be shown. Snapshot state, like [Bubbles].
 *
 * @param scope where the requests run; results are applied on its (main) dispatcher.
 * @param current the signed-in account; answers that arrive after it changed are dropped.
 */
class ContactClocks(private val scope: CoroutineScope, private val current: () -> ConnectedUser?) {
    private val offsets = mutableStateMapOf<BareJid, ZoneOffset>()

    /** The UTC offset of [jid]'s clock, if they have told us; `null` otherwise. */
    fun offset(jid: BareJid): ZoneOffset? = offsets[jid]

    /** Asks [jid]'s most available device for its clock's UTC offset in the background. Failures are only logged. */
    fun request(connected: ConnectedUser, jid: BareJid) {
        scope.launch {
            val offset = runInterruptible(Dispatchers.IO) { connected.localOffset(jid) }
            if (current() === connected && offset != null) offsets[jid] = offset
        }
    }

    /** Forgets every offset, e.g. on sign-out. */
    fun clear() = offsets.clear()
}
