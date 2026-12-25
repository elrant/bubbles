package team.elrant.bubbles

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import org.jivesoftware.smack.SmackException
import org.jivesoftware.smack.XMPPException
import org.jxmpp.jid.BareJid
import org.jxmpp.jid.EntityBareJid
import org.jxmpp.jid.impl.JidCreate
import org.jxmpp.stringprep.XmppStringprepException
import org.slf4j.LoggerFactory
import team.elrant.bubbles.model.ChatMessage
import team.elrant.bubbles.model.Contact
import team.elrant.bubbles.model.ConversationId
import team.elrant.bubbles.model.Settings
import team.elrant.bubbles.model.SignedInAccount
import team.elrant.bubbles.model.Status
import team.elrant.bubbles.store.AccountStore
import team.elrant.bubbles.store.SettingsStore
import team.elrant.bubbles.xmpp.ConnectedUser
import team.elrant.bubbles.xmpp.SendResult
import java.io.IOException

/**
 * Application state; everything the UI renders is observable from here.
 *
 * State is Compose snapshot state, so call everything from the Swing thread (for [signIn], from a
 * coroutine on [Dispatchers.Main]). Network work is pushed to [Dispatchers.IO], and Smack callbacks
 * are moved back to the main dispatcher before they touch state.
 *
 * @param accounts where the "Remember me" address is kept.
 * @param settingsStore where the user's [Settings] are kept.
 */
class Bubbles(accounts: AccountStore = AccountStore(), settingsStore: SettingsStore = SettingsStore()) {
    private val logger = LoggerFactory.getLogger(Bubbles::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** The settings and the "Remember me" address. */
    val preferences = Preferences(accounts, settingsStore, scope)

    /** OMEMO fingerprints and trust of the signed-in account and its contacts. */
    val omemoKeys = OmemoKeys { user }

    /** Passwords remembered in the system keyring. */
    val credentials = Credentials()

    /** The local time of contacts, as they report it. */
    val clocks = ContactClocks(scope) { user }

    /** The signed-in account, or `null` while on the sign-in screen. */
    var user by mutableStateOf<ConnectedUser?>(null)
        private set

    /** The signed-in account details used by the UI. */
    val signedInAccount: SignedInAccount? get() = user?.account

    /** Latest roster snapshot of [user]; refreshed whenever the roster or a presence changes. */
    var contacts by mutableStateOf<List<Contact>>(emptyList())
        private set

    /** Our own presence, as last chosen by the user. */
    var status by mutableStateOf(Status.Available)
        private set

    /** Our own personal (presence status) message; empty for none. */
    var personalMessage by mutableStateOf("")
        private set

    /** Conversations with an open window, in opening order. */
    val openConversations: List<ConversationId>
        field = mutableStateListOf<ConversationId>()

    /** The messages of each conversation since sign-in, oldest first; conversations without any are absent. */
    val histories: Map<ConversationId, List<ChatMessage>>
        field = mutableStateMapOf<ConversationId, SnapshotStateList<ChatMessage>>()

    /** Messages received per conversation since it was last opened; conversations without any are absent. */
    val unread: Map<ConversationId, Int>
        field = mutableStateMapOf<ConversationId, Int>()

    /**
     * Messages received per conversation since sign-in; conversations without any are absent. A change means the
     * conversation window should ask for attention (see [Settings.raiseOnMessage]).
     */
    val incoming: Map<ConversationId, Int>
        field = mutableStateMapOf<ConversationId, Int>()

    /** Conversations whose archived history has been requested since sign-in, so it is fetched once each. */
    private val pulled = mutableSetOf<ConversationId>()

    /** Saves the histories; started once the saved history has been loaded safely. */
    private val historyKeeper = HistoryKeeper(scope) { histories }

    /** Conversations whose window has the focus, i.e. whose latest messages are being read. */
    private val focused = mutableSetOf<ConversationId>()

    /** The stanza id of the last message of each conversation that we sent a read receipt for. */
    private val acknowledged = mutableMapOf<ConversationId, String>()

    private val avatars = mutableStateMapOf<BareJid, ImageBitmap>()

    /** The photo hash each avatar was last requested for (`null`: not known); see [requestAvatar]. */
    private val requestedAvatars = mutableMapOf<BareJid, String?>()
    private val avatarDispatcher = Dispatchers.IO.limitedParallelism(4)

    /** The display picture of [jid] (a contact or ourselves), or `null` if there is none or it hasn't loaded yet. */
    fun avatar(jid: BareJid): ImageBitmap? = avatars[jid]

    /** The roster entry for [jid], or a [Contact.stranger] placeholder if they aren't in the roster. */
    fun contact(jid: BareJid): Contact = contacts.firstOrNull { it.jid == jid } ?: Contact.stranger(jid)

    /**
     * Signs in as [address] (`name@server`) and switches the UI to the contact list. Cancelling the
     * calling coroutine aborts the attempt.
     *
     * @param address account address, `name@server`.
     * @param password account password; not stored.
     * @param status initial presence, published right after login.
     * @param rememberMe whether to save [address] for next time; `false` forgets any saved one.
     * @param rememberPassword whether to keep [password] in the system keyring; `false` deletes any kept one.
     * @throws SignInException if [address] isn't a valid bare JID, or connecting or logging in fails.
     */
    suspend fun signIn(
        address: String,
        password: String,
        status: Status,
        rememberMe: Boolean,
        rememberPassword: Boolean,
    ) {
        val jid = try {
            JidCreate.entityBareFrom(address)
        } catch (e: XmppStringprepException) {
            throw SignInException("“$address” isn't a valid address. Use name@server.", e)
        }
        logger.info("Attempting sign-in for: {}", jid)

        val connected = newConnection(jid, password)
        connect(connected, status)

        preferences.rememberAddress(address.takeIf { rememberMe })
        if (rememberPassword) credentials.save(address, password) else credentials.forget(address)
        this.status = status
        personalMessage = ""
        user = connected
        requestAvatar(connected, connected.jid, null)
        updateContacts(connected)
        logger.info("Roster: {}", contacts)
        historyKeeper.restore(connected, { user }, ::merge)
        pullHistory(connected, null)
    }

    /**
     * Returns to the sign-in screen, dropping contacts, conversations and history. The connection
     * is closed in the background. Does nothing when not signed in.
     */
    fun signOut() {
        val current = user ?: return
        user = null
        historyKeeper.finish()
        contacts = emptyList()
        openConversations.clear()
        histories.clear()
        unread.clear()
        incoming.clear()
        pulled.clear()
        clocks.clear()
        focused.clear()
        acknowledged.clear()
        avatars.clear()
        requestedAvatars.clear()
        status = Status.Available
        personalMessage = ""
        disconnectInBackground(current)
    }

    /**
     * A not yet connected [ConnectedUser] for [jid]. Its callbacks drop events from a connection that is no longer (or
     * not yet) the signed-in user.
     */
    private fun newConnection(jid: EntityBareJid, password: String) = ConnectedUser(
        username = jid.localpart.toString(),
        password = password,
        serviceName = jid.domain.toString(),
        onMessage = { source, from, message -> ifCurrent(source) { receive(from, message) } },
        onRead = { source, contact, id -> ifCurrent(source) { markSeen(contact, id) } },
        onReadElsewhere = { source, contact, id -> ifCurrent(source) { readElsewhere(contact, id) } },
        onSynced = { source, contact, messages ->
            ifCurrent(source) { merge(ConversationId.chatWith(contact), messages) }
        },
        onRosterChanged = { source -> ifCurrent(source) { updateContacts(source) } },
        requireApproval = { preferences.settings.requireDeviceApproval },
        onReconnected = { source -> ifCurrent(source) { catchUp(source) } },
    )

    /** Runs [action] on the main scope if [source] is still the signed-in user by then. */
    private fun ifCurrent(source: ConnectedUser, action: suspend () -> Unit) {
        scope.launch { if (user === source) action() }
    }

    /**
     * Connects and logs in [connected], then publishes [status] unless it is the default. On any
     * failure, including cancellation, the connection is closed again.
     *
     * @throws SignInException if connecting or logging in fails.
     */
    private suspend fun connect(connected: ConnectedUser, status: Status) {
        var established = false
        val failure = try {
            runInterruptible(Dispatchers.IO) {
                connected.initializeConnection()
                if (status != Status.Available) connected.setPresence(status, "")
            }
            established = true
            null
        } catch (e: SmackException) {
            e
        } catch (e: XMPPException) {
            e
        } catch (e: IOException) {
            e
        } finally {
            // Cancellation and unexpected errors propagate unchanged, but must not leave the connection open either.
            if (!established) disconnectInBackground(connected)
        }
        if (failure != null) {
            logger.error("Could not sign in as {}", connected.jid, failure)
            throw SignInException(failure.message ?: failure::class.simpleName.orEmpty(), failure)
        }
    }

    /** Closes [connected] on [Dispatchers.IO] without waiting; a failure to close is only logged. */
    private fun disconnectInBackground(connected: ConnectedUser) {
        scope.launch(Dispatchers.IO) {
            runCatching { connected.disconnect() }
                .onFailure { logger.warn("Could not close the connection of {}: {}", connected.jid, it.message) }
        }
    }

    /**
     * Sets our presence and personal message and broadcasts both.
     *
     * @param status new presence; defaults to the current one.
     * @param personalMessage new personal message, trimmed; defaults to the current one.
     */
    fun changePresence(status: Status = this.status, personalMessage: String = this.personalMessage) {
        this.status = status
        this.personalMessage = personalMessage.trim()
        publishPresence()
    }

    /** Sends the current [status] and [personalMessage] in the background; failures are only logged. */
    private fun publishPresence() {
        val current = user ?: return
        val status = status
        val message = personalMessage
        scope.launch(Dispatchers.IO) {
            runCatching { current.setPresence(status, message) }
                .onFailure { logger.error("Could not update presence: {}", it.message) }
        }
    }

    /**
     * Moves [jid] from roster group [from] into roster group [to] on the server, in the background. Other groups
     * of the contact are kept. A `null` [from] keeps all current groups (the contact was dragged out of a built-in
     * group); a `null` [to] only removes [from], leaving the contact ungrouped if it was its only group. Failures
     * are only logged; on success the roster push refreshes [contacts].
     */
    fun moveContact(jid: BareJid, from: String?, to: String?) {
        val current = user ?: return
        val groups = contact(jid).groups.filter { it != from }.let { if (to == null || to in it) it else it + to }
        scope.launch {
            try {
                runInterruptible(Dispatchers.IO) { current.setGroups(jid, groups) }
            } catch (e: SmackException) {
                logger.error("Could not move {} to group {}: {}", jid, to, e.message)
            } catch (e: XMPPException) {
                logger.error("Server refused moving {} to group {}: {}", jid, to, e.message)
            }
        }
    }

    /** Opens a window for [conversation], unless one is already open, and marks its messages read. */
    fun openConversation(conversation: ConversationId) {
        if (conversation !in openConversations) openConversations += conversation
        unread -= conversation
        val current = user ?: return
        // Avatars, clocks and the archive below are all about a contact; channels and threads have none of them yet.
        if (conversation.kind != ConversationId.Kind.DM) return
        requestAvatar(current, conversation.jid, contact(conversation.jid).avatarHash)
        pullHistory(current, conversation)
        clocks.request(current, conversation.jid)
    }

    /** Closes the window of [conversation]. Its history is kept until sign-out. */
    fun closeConversation(conversation: ConversationId) {
        openConversations -= conversation
        focused -= conversation
    }

    /**
     * Adds [text] to the history of [to] and sends it in the background, encrypted if [Settings.encryptMessages] is
     * on and the contact supports it. The history entry then shows whether it was encrypted, or that it failed.
     * Only chats with contacts can be sent to so far; for other kinds this logs and does nothing.
     */
    fun sendMessage(to: ConversationId, text: String) {
        val current = user ?: return
        if (to.kind != ConversationId.Kind.DM) {
            logger.warn("Not sending to the {} {}: only chats with contacts can be sent to so far", to.kind, to.jid)
            return
        }
        val history = mutableHistory(to)
        val pending = ChatMessage(text, outgoing = true, pending = true)
        history += pending
        val encrypt = preferences.settings.encryptMessages
        scope.launch {
            val report = withContext(Dispatchers.IO) { current.sendMessage(to.jid, text, encrypt) }
            val index = history.indexOf(pending)
            if (index >= 0) {
                history[index] = pending.copy(
                    encrypted = report.result == SendResult.Encrypted,
                    failed = report.result == SendResult.Failed,
                    pending = false,
                    id = report.id,
                )
                historyKeeper.schedule()
            }
        }
    }

    /**
     * Records an incoming message. Its conversation window is popped up, or, if it is closed and
     * [Settings.openOnMessage] is off, the contact is marked unread.
     */
    private fun receive(from: BareJid, message: ChatMessage) {
        val conversation = ConversationId.chatWith(from)
        val history = mutableHistory(conversation)
        // The same message can reach us more than once, e.g. as an offline message and from the archive.
        if (message.id != null && history.any { it.id == message.id }) return
        history += message
        historyKeeper.schedule()
        incoming[conversation] = (incoming[conversation] ?: 0) + 1
        if (conversation in openConversations || preferences.settings.openOnMessage) {
            openConversation(conversation)
        } else {
            unread[conversation] = (unread[conversation] ?: 0) + 1
        }
        if (conversation in focused) acknowledgeRead(conversation)
    }

    /**
     * Tells [conversation] whether its window has the focus. While it has, incoming messages count as read and are
     * acknowledged to the contact (see [Settings.sendReadReceipts]).
     */
    fun conversationFocused(conversation: ConversationId, hasFocus: Boolean) {
        if (hasFocus) {
            focused += conversation
            // Only chats with contacts have read receipts so far.
            if (conversation.kind == ConversationId.Kind.DM) acknowledgeRead(conversation)
        } else {
            focused -= conversation
        }
    }

    /**
     * Sends a read receipt for the latest message of the chat [conversation] with a contact, unless disabled, not asked
     * for, or already sent.
     */
    private fun acknowledgeRead(conversation: ConversationId) {
        val current = user
        val latest = histories[conversation]?.lastOrNull { !it.outgoing }
        val id = latest?.id
        if (current == null || !preferences.settings.sendReadReceipts || id == null) return
        if (!latest.markable || acknowledged[conversation] == id) return
        acknowledged[conversation] = id
        scope.launch(Dispatchers.IO) { current.readReceipts.markDisplayed(conversation.jid, id) }
    }

    /**
     * Another device of ours has read the conversation with [contact] up to their message [id]: it needs no unread mark
     * here, and no receipt from us.
     */
    private fun readElsewhere(contact: BareJid, id: String) {
        val conversation = ConversationId.chatWith(contact)
        acknowledged[conversation] = id
        unread -= conversation
    }

    /** Marks our messages to [contact] up to the one with stanza id [id] as read. */
    private fun markSeen(contact: BareJid, id: String) {
        val history = mutableHistory(ConversationId.chatWith(contact))
        val seen = history.indexOfFirst { it.id == id }
        if (seen < 0) return
        var changed = false
        for (index in 0..seen) {
            if (history[index].outgoing && !history[index].read) {
                history[index] = history[index].copy(read = true)
                changed = true
            }
        }
        if (changed) historyKeeper.schedule()
    }

    /**
     * Adds [messages] to the history of [conversation] in time order, skipping ones already there. Unlike [receive],
     * this never marks anything unread or opens a window: these messages are old or were sent by us.
     */
    private fun merge(conversation: ConversationId, messages: List<ChatMessage>) {
        val history = mutableHistory(conversation)
        val known = history.mapNotNullTo(mutableSetOf()) { it.id }
        val fresh = messages.filter { it.id?.let(known::add) ?: true }
        if (fresh.isEmpty()) return
        history += fresh
        history.sortBy { it.time }
        historyKeeper.schedule()
    }

    /**
     * Fetches archived messages from the server in the background and merges them into the histories: the latest ones
     * with anybody if [chat] is `null`, else of the chat [chat] with a contact, once per sign-in. Failures are only
     * logged; a failed chat is retried the next time its conversation is opened.
     */
    private fun pullHistory(connected: ConnectedUser, chat: ConversationId?) {
        if (chat != null && !pulled.add(chat)) return
        scope.launch {
            try {
                val fetched =
                    runInterruptible(Dispatchers.IO) { connected.archive?.fetch(chat?.jid, HISTORY_PAGE).orEmpty() }
                mergeArchived(connected, fetched)
            } catch (e: SmackException) {
                logger.warn("Could not pull the message history: {}", e.message)
                if (chat != null) pulled -= chat
            } catch (e: XMPPException) {
                logger.warn("Server refused the message history: {}", e.message)
                if (chat != null) pulled -= chat
            }
        }
    }

    /** Fetches what may have arrived while [connected] was offline, for the latest and the open chats. */
    private fun catchUp(connected: ConnectedUser) {
        pulled.clear()
        pullHistory(connected, null)
        openConversations.filter { it.kind == ConversationId.Kind.DM }.forEach { pullHistory(connected, it) }
    }

    /** Merges [fetched] archive messages, by contact, into the chats with them; drops them if [connected] has gone. */
    private fun mergeArchived(connected: ConnectedUser, fetched: Map<BareJid, List<ChatMessage>>) {
        if (user !== connected) return
        for ((jid, messages) in fetched) merge(ConversationId.chatWith(jid), messages)
    }

    /** Takes a fresh roster snapshot from [connected] and requests any new or changed avatars. */
    private fun updateContacts(connected: ConnectedUser) {
        contacts = connected.contacts()
        contacts.forEach { requestAvatar(connected, it.jid, it.avatarHash) }
    }

    /**
     * Fetches and decodes the avatar of [jid] in the background the first time it is requested, and
     * again whenever their presence advertises a different photo [hash] (`null`: not advertised).
     * Failures are only logged; the fetch is retried when the hash next changes.
     */
    private fun requestAvatar(connected: ConnectedUser, jid: BareJid, hash: String?) {
        if (jid in requestedAvatars && (hash == null || hash == requestedAvatars[jid])) return
        requestedAvatars[jid] = hash
        scope.launch { updateAvatar(connected, jid, hash) }
    }

    /** Loads the avatar of [jid] for [requestAvatar]; on failure, logs and keeps the current one. */
    private suspend fun updateAvatar(connected: ConnectedUser, jid: BareJid, hash: String?) {
        try {
            val picture = loadAvatar(connected, jid)
            // Drop the result if we signed out or a newer request superseded this one meanwhile.
            if (user === connected && requestedAvatars[jid] == hash) {
                if (picture == null) avatars -= jid else avatars[jid] = picture
            }
        } catch (e: SmackException) {
            logger.warn("Could not fetch the avatar of {}: {}", jid, e.message)
        } catch (e: XMPPException) {
            logger.warn("Server returned an error for the avatar of {}: {}", jid, e.message)
        } catch (e: IllegalArgumentException) {
            logger.warn("Could not decode the avatar of {}: {}", jid, e.message)
        }
    }

    /**
     * Fetches and decodes the avatar of [jid]; `null` if they have none. Cancelling interrupts the
     * blocking fetch.
     *
     * @throws SmackException or [XMPPException] if the request fails.
     * @throws IllegalArgumentException if the image can't be decoded.
     */
    private suspend fun loadAvatar(connected: ConnectedUser, jid: BareJid): ImageBitmap? =
        runInterruptible(avatarDispatcher) {
            connected.avatar(jid)?.let { Image.makeFromEncoded(it).toComposeImageBitmap() }
        }

    /** The history of [conversation], created if missing. Not for use during composition (see [history]). */
    private fun mutableHistory(conversation: ConversationId) = histories.getOrPut(conversation) { mutableStateListOf() }

    /** Disconnects for good. Blocking; the UI exits the process afterwards (see `exitApplication`). */
    fun shutdown() {
        logger.info("Shutting down Bubbles...")
        historyKeeper.finishBlocking()
        runCatching { user?.disconnect() }
    }

    private companion object {
        /** How many of the most recent archived messages one history request asks for. */
        const val HISTORY_PAGE = 50
    }
}
