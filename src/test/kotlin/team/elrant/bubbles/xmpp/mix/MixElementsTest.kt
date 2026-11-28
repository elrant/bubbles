package team.elrant.bubbles.xmpp.mix

import org.jivesoftware.smack.packet.IQ
import org.jivesoftware.smack.packet.XmlEnvironment
import org.jivesoftware.smack.parsing.SmackParsingException
import org.jivesoftware.smack.util.PacketParserUtils
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.jxmpp.JxmppContext
import org.jxmpp.jid.impl.JidCreate
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Unit tests for MIX (`urn:xmpp:mix:core:1`), MIX-PAM (XEP-0405), and XEP-0421 elements and providers. */
class MixElementsTest {
    /** Round-trips `<mix>` carrying both `<jid>` and `<nick>`. */
    @Test
    fun mixMessageRoundTripsFull() {
        val xml =
            """<mix xmlns="urn:xmpp:mix:core:1">""" +
                """<jid>hecate@shakespeare.example</jid><nick>thirdwitch</nick></mix>"""

        val parsed = MixMessageElementProvider.INSTANCE.parse(PacketParserUtils.getParserFor(xml))
        assertEquals(JidCreate.bareFrom("hecate@shakespeare.example"), parsed.jid)
        assertEquals("thirdwitch", parsed.nick)

        val reparsed = MixMessageElementProvider.INSTANCE.parse(
            PacketParserUtils.getParserFor(parsed.toXML(XmlEnvironment.EMPTY).toString()),
        )
        assertEquals(parsed, reparsed)
    }

    /** Round-trips `<mix>` with only `<nick>` and with no child elements. */
    @Test
    fun mixMessageRoundTripsPartial() {
        val nickOnlyXml = """<mix xmlns="urn:xmpp:mix:core:1"><nick>witch</nick></mix>"""
        val nickOnly = MixMessageElementProvider.INSTANCE.parse(PacketParserUtils.getParserFor(nickOnlyXml))
        assertNull(nickOnly.jid)
        assertEquals("witch", nickOnly.nick)

        val emptyXml = """<mix xmlns="urn:xmpp:mix:core:1"/>"""
        val empty = MixMessageElementProvider.INSTANCE.parse(PacketParserUtils.getParserFor(emptyXml))
        assertNull(empty.jid)
        assertNull(empty.nick)
        assertEquals("<mix xmlns='urn:xmpp:mix:core:1'/>", empty.toXML(XmlEnvironment.EMPTY).toString())
    }

    /** Ignores a malformed `<jid>` inside `<mix>` while preserving `<nick>`. */
    @Test
    fun mixMessageIgnoresBadJid() {
        val xml = """<mix xmlns="urn:xmpp:mix:core:1"><jid>bad jid@example.com</jid><nick>alice</nick></mix>"""
        val parsed = MixMessageElementProvider.INSTANCE.parse(PacketParserUtils.getParserFor(xml))
        assertNull(parsed.jid)
        assertEquals("alice", parsed.nick)
    }

    /** Round-trips `<occupant-id>` and rejects missing or blank identifiers. */
    @Test
    fun occupantIdRoundTripsAndChecks() {
        val xml = """<occupant-id xmlns="urn:xmpp:occupant-id:0" id="dd72603deec90a38"/>"""
        val parsed = OccupantIdProvider.INSTANCE.parse(PacketParserUtils.getParserFor(xml))
        assertEquals("dd72603deec90a38", parsed.id)

        val reparsed = OccupantIdProvider.INSTANCE.parse(
            PacketParserUtils.getParserFor(parsed.toXML(XmlEnvironment.EMPTY).toString()),
        )
        assertEquals(parsed, reparsed)

        val missing = """<occupant-id xmlns="urn:xmpp:occupant-id:0"/>"""
        assertFailsWith<SmackParsingException.RequiredAttributeMissingException> {
            OccupantIdProvider.INSTANCE.parse(PacketParserUtils.getParserFor(missing))
        }
        assertFailsWith<IllegalArgumentException> {
            OccupantIdElement("   ")
        }
    }

    /** Round-trips `<join>` in both request and server result forms. */
    @Test
    fun mixJoinRoundTripsBothForms() {
        val requestXml =
            """<join xmlns="urn:xmpp:mix:core:1">""" +
                """<subscribe node="urn:xmpp:mix:nodes:messages"/>""" +
                """<subscribe node="urn:xmpp:mix:nodes:participants"/>""" +
                """<nick>thirdwitch</nick></join>"""
        val request = MixJoinElementProvider.INSTANCE.parse(PacketParserUtils.getParserFor(requestXml))
        assertEquals(setOf(MixNodes.MESSAGES, MixNodes.PARTICIPANTS), request.subscriptions)
        assertEquals("thirdwitch", request.nick)
        assertNull(request.jid)
        assertNull(request.id)

        val reparsedRequest = MixJoinElementProvider.INSTANCE.parse(
            PacketParserUtils.getParserFor(request.toXML(XmlEnvironment.EMPTY).toString()),
        )
        assertEquals(request, reparsedRequest)

        val resultXml =
            """<join xmlns="urn:xmpp:mix:core:1" jid="123456#coven@mix.shakespeare.example" id="123456">""" +
                """<subscribe node="urn:xmpp:mix:nodes:messages"/><nick>thirdwitch</nick></join>"""
        val result = MixJoinElementProvider.INSTANCE.parse(PacketParserUtils.getParserFor(resultXml))
        assertEquals(JidCreate.bareFrom("123456#coven@mix.shakespeare.example"), result.jid)
        assertEquals("123456", result.id)
        assertEquals(setOf(MixNodes.MESSAGES), result.subscriptions)
        assertEquals("thirdwitch", result.nick)

        val reparsedResult = MixJoinElementProvider.INSTANCE.parse(
            PacketParserUtils.getParserFor(result.toXML(XmlEnvironment.EMPTY).toString()),
        )
        assertEquals(result, reparsedResult)
    }

    /** Round-trips XEP-0405 `<client-join>` `set` requests and `result` responses. */
    @Test
    fun clientJoinIqRoundTrips() {
        val channel = JidCreate.bareFrom("coven@mix.shakespeare.example")
        val iq = MixClientJoinIq(
            channel = channel,
            join = MixJoinElement(subscriptions = setOf(MixNodes.MESSAGES), nick = "thirdwitch"),
        ).apply {
            type = IQ.Type.set
            stanzaId = "join-1"
        }

        val parsed = PacketParserUtils.parseStanza(
            PacketParserUtils.getParserFor(iq.toXML(XmlEnvironment.EMPTY).toString()),
            XmlEnvironment.EMPTY,
            JxmppContext.getDefaultContext(),
        )
        val parsedJoin = assertIs<MixClientJoinIq>(parsed)
        assertEquals(IQ.Type.set, parsedJoin.type)
        assertEquals(channel, parsedJoin.channel)
        assertEquals(setOf(MixNodes.MESSAGES), parsedJoin.join.subscriptions)
        assertEquals("thirdwitch", parsedJoin.join.nick)

        val resultXml =
            """<iq type="result" from="hag66@shakespeare.example" """ +
                """to="hag66@shakespeare.example/pda" id="join-1">""" +
                """<client-join xmlns="urn:xmpp:mix:pam:2">""" +
                """<join xmlns="urn:xmpp:mix:core:1" jid="123456#coven@mix.shakespeare.example">""" +
                """<subscribe node="urn:xmpp:mix:nodes:messages"/><nick>thirdwitch</nick>""" +
                """</join></client-join></iq>"""
        val parsedResult = assertIs<MixClientJoinIq>(
            PacketParserUtils.parseStanza(
                PacketParserUtils.getParserFor(resultXml),
                XmlEnvironment.EMPTY,
                JxmppContext.getDefaultContext(),
            ),
        )
        assertEquals(IQ.Type.result, parsedResult.type)
        assertNull(parsedResult.channel)
        assertEquals(JidCreate.bareFrom("123456#coven@mix.shakespeare.example"), parsedResult.join.jid)
        assertEquals("thirdwitch", parsedResult.join.nick)
        assertEquals(setOf(MixNodes.MESSAGES), parsedResult.join.subscriptions)
    }

    /** Round-trips XEP-0405 `<client-leave>` `set` requests and empty `result` responses. */
    @Test
    fun clientLeaveIqRoundTrips() {
        val channel = JidCreate.bareFrom("coven@mix.shakespeare.example")
        val leaveIq = MixClientLeaveIq(channel = channel).apply {
            type = IQ.Type.set
            stanzaId = "leave-1"
        }
        val parsedLeave = assertIs<MixClientLeaveIq>(
            PacketParserUtils.parseStanza(
                PacketParserUtils.getParserFor(leaveIq.toXML(XmlEnvironment.EMPTY).toString()),
                XmlEnvironment.EMPTY,
                JxmppContext.getDefaultContext(),
            ),
        )
        assertEquals(IQ.Type.set, parsedLeave.type)
        assertEquals(channel, parsedLeave.channel)
        assertTrue(parsedLeave.includeLeaveChild)

        val resultXml =
            """<iq type="result" from="hag66@shakespeare.example" """ +
                """to="hag66@shakespeare.example/pda" id="leave-1">""" +
                """<client-leave xmlns="urn:xmpp:mix:pam:2"/></iq>"""
        val parsedResult = assertIs<MixClientLeaveIq>(
            PacketParserUtils.parseStanza(
                PacketParserUtils.getParserFor(resultXml),
                XmlEnvironment.EMPTY,
                JxmppContext.getDefaultContext(),
            ),
        )
        assertEquals(IQ.Type.result, parsedResult.type)
        assertNull(parsedResult.channel)
        assertFalse(parsedResult.includeLeaveChild)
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
