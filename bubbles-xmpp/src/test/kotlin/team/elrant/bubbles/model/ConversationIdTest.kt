package team.elrant.bubbles.model

import org.junit.jupiter.api.Test
import org.jxmpp.jid.impl.JidCreate
import org.jxmpp.stringprep.XmppStringprepException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Unit tests for how a [ConversationId] is saved and read back. */
class ConversationIdTest {
    private val jid = JidCreate.bareFrom("coven@mix.shakespeare.example")

    /** A chat with a contact is saved as the bare JID that older versions used, so old saved history still loads. */
    @Test
    fun directMessageIsSavedAsBareJid() {
        assertEquals("coven@mix.shakespeare.example", ConversationId.chatWith(jid).savedKey)
        assertEquals(ConversationId.chatWith(jid), ConversationId.parse("coven@mix.shakespeare.example"))
    }

    /** Every kind reads back as what was saved. */
    @Test
    fun everyKindRoundTrips() {
        for (kind in ConversationId.Kind.entries) {
            val id = ConversationId(kind, jid)
            assertEquals(id, ConversationId.parse(id.savedKey))
        }
    }

    /** Channels and threads carry their kind in the key. */
    @Test
    fun otherKindsAreSavedWithAPrefix() {
        assertEquals("channel:coven@mix.shakespeare.example", ConversationId(ConversationId.Kind.CHANNEL, jid).savedKey)
        assertEquals("thread:coven@mix.shakespeare.example", ConversationId(ConversationId.Kind.THREAD, jid).savedKey)
    }

    /** A contact whose address merely starts like a kind name is still a contact. */
    @Test
    fun lookalikeAddressIsAContact() {
        val contact = JidCreate.bareFrom("channelbot@shakespeare.example")
        assertEquals(ConversationId.chatWith(contact), ConversationId.parse(contact.toString()))
    }

    /** A key with an invalid JID is refused, so the caller can skip it and log why. */
    @Test
    fun invalidJidIsRefused() {
        assertFailsWith<XmppStringprepException> { ConversationId.parse("channel:not a jid@") }
    }
}
