package team.elrant.bubbles.xmpp.mix

import org.jivesoftware.smack.packet.Message
import org.jivesoftware.smack.packet.StanzaBuilder
import org.jivesoftware.smack.packet.StreamOpen
import org.jivesoftware.smack.packet.XmlEnvironment
import org.jivesoftware.smack.util.PacketParserUtils
import org.jivesoftware.smackx.sid.element.OriginIdElement
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.jxmpp.JxmppContext
import org.jxmpp.jid.impl.JidCreate
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Unit tests for [MixChannelMessages] stanza parsing, filtering, and outgoing message construction. */
class MixChannelMessagesTest {
    /** Parses a full incoming MIX groupchat message with stanza-id, occupant-id, nick, jid, and delay. */
    @Test
    fun parsesFullMixMessage() {
        val xml =
            """<message type="groupchat" from="coven@mix.shakespeare.example/123456" """ +
                """to="hag66@shakespeare.example/pda" id="923456">""" +
                """<body>Harpier cries: 'tis time, 'tis time.</body>""" +
                """<mix xmlns="urn:xmpp:mix:core:1">""" +
                """<jid>hecate@shakespeare.example</jid><nick>thirdwitch</nick></mix>""" +
                """<stanza-id xmlns="urn:xmpp:sid:0" id="other-id" by="hag66@shakespeare.example"/>""" +
                """<stanza-id xmlns="urn:xmpp:sid:0" id="channel-sid-42" by="coven@mix.shakespeare.example"/>""" +
                """<origin-id xmlns="urn:xmpp:sid:0" id="client-origin-7"/>""" +
                """<occupant-id xmlns="urn:xmpp:occupant-id:0" id="occ-999"/>""" +
                """<delay xmlns="urn:xmpp:delay" stamp="2026-11-28T12:00:00Z"/>""" +
                """</message>"""

        val stanza = parseMessage(xml)
        assertTrue(MixChannelMessages.INCOMING_FILTER.accept(stanza))

        val model = assertNotNull(MixChannelMessages.parseIncoming(stanza))
        assertEquals(JidCreate.bareFrom("coven@mix.shakespeare.example"), model.channel)
        assertEquals("channel-sid-42", model.stanzaId)
        assertEquals("occ-999", model.occupantId)
        assertEquals("Harpier cries: 'tis time, 'tis time.", model.body)
        assertEquals("thirdwitch", model.nick)
        assertEquals(JidCreate.bareFrom("hecate@shakespeare.example"), model.senderJid)
        assertEquals("123456", model.participantId)
        assertEquals("client-origin-7", model.originId)
        assertEquals(Instant.parse("2026-11-28T12:00:00Z"), model.timestamp)
    }

    /** Falls back to the first stanza-id when none has a `by` attribute matching the channel JID. */
    @Test
    fun fallsBackToFirstStanzaId() {
        val xml =
            """<message type="groupchat" from="coven@mix.shakespeare.example/abc" """ +
                """to="hag66@shakespeare.example/pda">""" +
                """<body>Hello</body>""" +
                """<mix xmlns="urn:xmpp:mix:core:1"><nick>alice</nick></mix>""" +
                """<stanza-id xmlns="urn:xmpp:sid:0" id="fallback-sid" by="mix.shakespeare.example"/>""" +
                """<occupant-id xmlns="urn:xmpp:occupant-id:0" id="occ-1"/>""" +
                """</message>"""

        val model = assertNotNull(MixChannelMessages.parseIncoming(parseMessage(xml)))
        assertEquals("fallback-sid", model.stanzaId)
        assertEquals("occ-1", model.occupantId)
        assertEquals("alice", model.nick)
        assertNull(model.senderJid)
    }

    /** Ignores incoming MIX messages missing either `<stanza-id/>` or `<occupant-id/>`. */
    @Test
    fun ignoresMissingRequiredIds() {
        val noStanzaId =
            """<message type="groupchat" from="coven@mix.shakespeare.example/1" """ +
                """to="hag66@shakespeare.example/pda">""" +
                """<body>No sid</body>""" +
                """<mix xmlns="urn:xmpp:mix:core:1"><nick>alice</nick></mix>""" +
                """<occupant-id xmlns="urn:xmpp:occupant-id:0" id="occ-1"/>""" +
                """</message>"""
        assertNull(MixChannelMessages.parseIncoming(parseMessage(noStanzaId)))

        val noOccupantId =
            """<message type="groupchat" from="coven@mix.shakespeare.example/1" """ +
                """to="hag66@shakespeare.example/pda">""" +
                """<body>No occupant</body>""" +
                """<mix xmlns="urn:xmpp:mix:core:1"><nick>alice</nick></mix>""" +
                """<stanza-id xmlns="urn:xmpp:sid:0" id="sid-1" by="coven@mix.shakespeare.example"/>""" +
                """</message>"""
        assertNull(MixChannelMessages.parseIncoming(parseMessage(noOccupantId)))
    }

    /** Ignores non-MIX groupchat, non-groupchat, and bodyless messages. */
    @Test
    fun ignoresNonMixAndBodyless() {
        val plainGroupchat =
            """<message type="groupchat" from="room@conference.example/nick" to="me@example/res">""" +
                """<body>Classic MUC</body>""" +
                """<stanza-id xmlns="urn:xmpp:sid:0" id="sid-1" by="room@conference.example"/>""" +
                """<occupant-id xmlns="urn:xmpp:occupant-id:0" id="occ-1"/>""" +
                """</message>"""
        val mucStanza = parseMessage(plainGroupchat)
        assertFalse(MixChannelMessages.INCOMING_FILTER.accept(mucStanza))
        assertNull(MixChannelMessages.parseIncoming(mucStanza))

        val directChat =
            """<message type="chat" from="coven@mix.shakespeare.example/1" to="me@example/res">""" +
                """<body>Direct</body>""" +
                """<mix xmlns="urn:xmpp:mix:core:1"><nick>alice</nick></mix>""" +
                """<stanza-id xmlns="urn:xmpp:sid:0" id="sid-1" by="coven@mix.shakespeare.example"/>""" +
                """<occupant-id xmlns="urn:xmpp:occupant-id:0" id="occ-1"/>""" +
                """</message>"""
        val chatStanza = parseMessage(directChat)
        assertFalse(MixChannelMessages.INCOMING_FILTER.accept(chatStanza))
        assertNull(MixChannelMessages.parseIncoming(chatStanza))

        val noBody =
            """<message type="groupchat" from="coven@mix.shakespeare.example/1" to="me@example/res">""" +
                """<mix xmlns="urn:xmpp:mix:core:1"><nick>alice</nick></mix>""" +
                """<stanza-id xmlns="urn:xmpp:sid:0" id="sid-1" by="coven@mix.shakespeare.example"/>""" +
                """<occupant-id xmlns="urn:xmpp:occupant-id:0" id="occ-1"/>""" +
                """</message>"""
        assertNull(MixChannelMessages.parseIncoming(parseMessage(noBody)))
    }

    /** Builds an outgoing groupchat message addressed to the channel bare JID with an `<origin-id/>`. */
    @Test
    fun buildsOutgoingMixMessage() {
        val channel = JidCreate.bareFrom("coven@mix.shakespeare.example")
        val origin = OriginIdElement("origin-abc-123")
        val outgoing = MixChannelMessages.buildOutgoingMessage(
            builder = StanzaBuilder.buildMessage("stanza-1"),
            channel = channel,
            body = "When shall we three meet again?",
            originId = origin,
        )

        val reparsed = parseMessage(outgoing.toXML(XmlEnvironment.EMPTY).toString())
        assertEquals(Message.Type.groupchat, reparsed.type)
        assertEquals(channel, reparsed.to)
        assertEquals("When shall we three meet again?", reparsed.body)
        assertEquals("origin-abc-123", OriginIdElement.getOriginId(reparsed)?.id)
    }

    /** Verifies a detached manager reports send, join, and leave failures without throwing. */
    @Test
    fun detachedManagerFailsCleanly() {
        val manager = MixChannelMessages()
        val channel = JidCreate.bareFrom("coven@mix.shakespeare.example")

        val sendResult = manager.sendMessage(channel, "hello")
        assertFalse(sendResult.sent)
        assertTrue(sendResult.originId.isNotBlank())
        assertNull(manager.joinChannel(channel, nick = "alice"))
        assertFalse(manager.leaveChannel(channel))
    }

    /** Parses [xml] into a Smack [Message] in the `jabber:client` stream namespace using registered providers. */
    private fun parseMessage(xml: String): Message {
        val parser = PacketParserUtils.getParserFor("<stream xmlns='${StreamOpen.CLIENT_NAMESPACE}'>$xml</stream>")
        parser.nextTag()
        return assertIs(
            PacketParserUtils.parseStanza(
                parser,
                XmlEnvironment.builder().withNamespace(StreamOpen.CLIENT_NAMESPACE).build(),
                JxmppContext.getDefaultContext(),
            ),
        )
    }

    /** Registers MIX providers before running tests in this class. */
    companion object {
        /** Registers Smack providers once for all tests. */
        @BeforeAll
        @JvmStatic
        fun registerProviders() {
            MixProviders.register()
        }
    }
}
