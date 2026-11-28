package team.elrant.bubbles.xmpp.mix

import org.jivesoftware.smack.packet.IQ
import org.jivesoftware.smack.packet.IqData
import org.jivesoftware.smack.packet.XmlEnvironment
import org.jivesoftware.smack.provider.IqProvider
import org.jivesoftware.smack.xml.XmlPullParser
import org.jxmpp.JxmppContext
import org.jxmpp.jid.BareJid
import org.jxmpp.jid.impl.JidCreate
import org.jxmpp.stringprep.XmppStringprepException
import org.slf4j.LoggerFactory

/**
 * XEP-0405 `<client-join xmlns="urn:xmpp:mix:pam:2"/>` IQ stanza for joining a MIX channel via the user's server.
 *
 * @property channel bare JID of the MIX channel to join; present on `set` requests and optional on `result` stanzas.
 * @property join nested XEP-0369 `<join/>` payload specifying subscriptions and nickname (or server confirmation).
 */
class MixClientJoinIq(val channel: BareJid?, val join: MixJoinElement) : IQ(ELEMENT, NAMESPACE) {
    override fun getIQChildElementBuilder(xml: IQChildElementXmlStringBuilder): IQChildElementXmlStringBuilder {
        xml.optAttribute(ATTR_CHANNEL, channel)
        xml.rightAngleBracket()
        xml.append(join)
        return xml
    }

    /** Constants for [MixClientJoinIq]. */
    companion object {
        /** IQ child element name. */
        const val ELEMENT: String = "client-join"

        /** XML namespace (`urn:xmpp:mix:pam:2`). */
        const val NAMESPACE: String = MixNodes.PAM_NAMESPACE

        /** Attribute naming the MIX channel bare JID. */
        const val ATTR_CHANNEL: String = "channel"
    }
}

/** Smack [IqProvider] for [MixClientJoinIq] (`<client-join xmlns="urn:xmpp:mix:pam:2"/>`). */
class MixClientJoinIqProvider : IqProvider<MixClientJoinIq>() {
    override fun parse(
        parser: XmlPullParser,
        initialDepth: Int,
        iqData: IqData?,
        xmlEnvironment: XmlEnvironment?,
        jxmppContext: JxmppContext?,
    ): MixClientJoinIq {
        val channel = parser.getAttributeValue(null, MixClientJoinIq.ATTR_CHANNEL)?.let(::parseBareJid)
        var join: MixJoinElement? = null
        var done = false
        while (!done) {
            when (parser.next()) {
                XmlPullParser.Event.START_ELEMENT -> {
                    if (parser.name == MixJoinElement.ELEMENT && parser.namespace == MixJoinElement.NAMESPACE) {
                        join = MixJoinElementProvider.INSTANCE.parse(parser, xmlEnvironment, jxmppContext)
                    }
                }

                XmlPullParser.Event.END_ELEMENT -> {
                    if (parser.depth == initialDepth) done = true
                }

                XmlPullParser.Event.END_DOCUMENT -> {
                    done = true
                }

                else -> {
                    // Ignore whitespace, comments, and other non-structural XML events.
                }
            }
        }
        return MixClientJoinIq(channel = channel, join = join ?: MixJoinElement())
    }

    /** Parses [raw] as a [BareJid], logging and returning `null` if malformed. */
    private fun parseBareJid(raw: String): BareJid? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return try {
            JidCreate.bareFrom(trimmed)
        } catch (e: XmppStringprepException) {
            logger.warn("Ignoring malformed channel attribute on <client-join> '{}': {}", trimmed, e.message)
            null
        }
    }

    /** Singleton instance and logger for [MixClientJoinIqProvider]. */
    companion object {
        /** Reusable stateless provider instance. */
        val INSTANCE: MixClientJoinIqProvider = MixClientJoinIqProvider()

        private val logger = LoggerFactory.getLogger(MixClientJoinIqProvider::class.java)
    }
}

/**
 * XEP-0405 `<client-leave xmlns="urn:xmpp:mix:pam:2"/>` IQ stanza for leaving a MIX channel via the user's server.
 *
 * @property channel bare JID of the MIX channel to leave; present on `set` requests and optional on `result` stanzas.
 * @property includeLeaveChild whether to serialise the nested `<leave xmlns="urn:xmpp:mix:core:1"/>` element.
 */
class MixClientLeaveIq(val channel: BareJid?, val includeLeaveChild: Boolean = true) : IQ(ELEMENT, NAMESPACE) {
    override fun getIQChildElementBuilder(xml: IQChildElementXmlStringBuilder): IQChildElementXmlStringBuilder {
        xml.optAttribute(ATTR_CHANNEL, channel)
        if (includeLeaveChild) {
            xml.rightAngleBracket()
            xml.append(MixLeaveElement)
        } else {
            xml.setEmptyElement()
        }
        return xml
    }

    /** Constants for [MixClientLeaveIq]. */
    companion object {
        /** IQ child element name. */
        const val ELEMENT: String = "client-leave"

        /** XML namespace (`urn:xmpp:mix:pam:2`). */
        const val NAMESPACE: String = MixNodes.PAM_NAMESPACE

        /** Attribute naming the MIX channel bare JID. */
        const val ATTR_CHANNEL: String = "channel"
    }
}

/** Smack [IqProvider] for [MixClientLeaveIq] (`<client-leave xmlns="urn:xmpp:mix:pam:2"/>`). */
class MixClientLeaveIqProvider : IqProvider<MixClientLeaveIq>() {
    override fun parse(
        parser: XmlPullParser,
        initialDepth: Int,
        iqData: IqData?,
        xmlEnvironment: XmlEnvironment?,
        jxmppContext: JxmppContext?,
    ): MixClientLeaveIq {
        val channel = parser.getAttributeValue(null, MixClientLeaveIq.ATTR_CHANNEL)?.let(::parseBareJid)
        var hasLeave = false
        var done = false
        while (!done) {
            when (parser.next()) {
                XmlPullParser.Event.START_ELEMENT -> {
                    if (parser.name == MixLeaveElement.ELEMENT && parser.namespace == MixLeaveElement.NAMESPACE) {
                        hasLeave = true
                    }
                }

                XmlPullParser.Event.END_ELEMENT -> {
                    if (parser.depth == initialDepth) done = true
                }

                XmlPullParser.Event.END_DOCUMENT -> {
                    done = true
                }

                else -> {
                    // Ignore whitespace, comments, and other non-structural XML events.
                }
            }
        }
        return MixClientLeaveIq(channel = channel, includeLeaveChild = hasLeave)
    }

    /** Parses [raw] as a [BareJid], logging and returning `null` if malformed. */
    private fun parseBareJid(raw: String): BareJid? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return try {
            JidCreate.bareFrom(trimmed)
        } catch (e: XmppStringprepException) {
            logger.warn("Ignoring malformed channel attribute on <client-leave> '{}': {}", trimmed, e.message)
            null
        }
    }

    /** Singleton instance and logger for [MixClientLeaveIqProvider]. */
    companion object {
        /** Reusable stateless provider instance. */
        val INSTANCE: MixClientLeaveIqProvider = MixClientLeaveIqProvider()

        private val logger = LoggerFactory.getLogger(MixClientLeaveIqProvider::class.java)
    }
}
