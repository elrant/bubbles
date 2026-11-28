package team.elrant.bubbles.xmpp.mix

import org.jivesoftware.smack.packet.ExtensionElement
import org.jivesoftware.smack.packet.XmlEnvironment
import org.jivesoftware.smack.provider.ExtensionElementProvider
import org.jivesoftware.smack.util.XmlStringBuilder
import org.jivesoftware.smack.xml.XmlPullParser
import org.jxmpp.JxmppContext
import org.jxmpp.jid.BareJid
import org.jxmpp.jid.impl.JidCreate
import org.jxmpp.stringprep.XmppStringprepException
import org.slf4j.LoggerFactory
import javax.xml.namespace.QName

/**
 * XEP-0369 `<join xmlns="urn:xmpp:mix:core:1"/>` element used both directly and inside XEP-0405 `<client-join/>`.
 *
 * @property subscriptions MIX node URIs subscribed to (e.g. [MixNodes.MESSAGES]).
 * @property nick requested or confirmed nickname in the channel; `null` if omitted.
 * @property jid participant proxy bare JID returned by the server (e.g. `participant-id#channel@mix.domain`); `null`
 *   in requests or when the server omits it.
 * @property id legacy/alternate participant identifier attribute returned by some servers; `null` when omitted.
 */
data class MixJoinElement(
    val subscriptions: Set<String> = emptySet(),
    val nick: String? = null,
    val jid: BareJid? = null,
    val id: String? = null,
) : ExtensionElement {
    override fun getElementName(): String = ELEMENT

    override fun getNamespace(): String = NAMESPACE

    override fun toXML(xmlEnvironment: XmlEnvironment?): XmlStringBuilder {
        val xml = XmlStringBuilder(this)
        xml.optAttribute(ATTR_JID, jid)
        xml.optAttribute(ATTR_ID, id)
        if (subscriptions.isEmpty() && nick == null) {
            xml.closeEmptyElement()
        } else {
            xml.rightAngleBracket()
            for (node in subscriptions.sorted()) {
                xml.halfOpenElement(ELEMENT_SUBSCRIBE)
                xml.attribute(ATTR_NODE, node)
                xml.closeEmptyElement()
            }
            xml.optElement(ELEMENT_NICK, nick)
            xml.closeElement(this)
        }
        return xml
    }

    /** Constants for [MixJoinElement]. */
    companion object {
        /** XML element name. */
        const val ELEMENT: String = "join"

        /** XML namespace (`urn:xmpp:mix:core:1`). */
        const val NAMESPACE: String = MixNodes.CORE_NAMESPACE

        /** Attribute carrying the server-assigned participant proxy JID in join results. */
        const val ATTR_JID: String = "jid"

        /** Attribute carrying the server-assigned participant identifier in join results. */
        const val ATTR_ID: String = "id"

        /** Child element subscribing to a MIX pubsub node. */
        const val ELEMENT_SUBSCRIBE: String = "subscribe"

        /** Attribute on `<subscribe/>` naming the node URI. */
        const val ATTR_NODE: String = "node"

        /** Child element carrying the participant nickname. */
        const val ELEMENT_NICK: String = "nick"

        /** Qualified XML name of `<join xmlns="urn:xmpp:mix:core:1"/>`. */
        val QNAME: QName = QName(NAMESPACE, ELEMENT)
    }
}

/** Smack [ExtensionElementProvider] for [MixJoinElement] (`<join xmlns="urn:xmpp:mix:core:1"/>`). */
class MixJoinElementProvider : ExtensionElementProvider<MixJoinElement>() {
    override fun parse(
        parser: XmlPullParser,
        initialDepth: Int,
        xmlEnvironment: XmlEnvironment?,
        jxmppContext: JxmppContext?,
    ): MixJoinElement {
        val jid = parser.getAttributeValue(null, MixJoinElement.ATTR_JID)?.let(::parseBareJid)
        val id = parser.getAttributeValue(null, MixJoinElement.ATTR_ID)?.takeIf { it.isNotBlank() }
        val subscriptions = linkedSetOf<String>()
        var nick: String? = null
        var done = false
        while (!done) {
            when (parser.next()) {
                XmlPullParser.Event.START_ELEMENT -> {
                    when (parser.name) {
                        MixJoinElement.ELEMENT_SUBSCRIBE -> {
                            val node = parser.getAttributeValue(null, MixJoinElement.ATTR_NODE)
                            if (!node.isNullOrBlank()) subscriptions.add(node)
                        }

                        MixJoinElement.ELEMENT_NICK -> {
                            nick = parser.nextText().takeIf { it.isNotEmpty() }
                        }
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
        return MixJoinElement(subscriptions = subscriptions, nick = nick, jid = jid, id = id)
    }

    /** Parses [raw] as a [BareJid], logging and returning `null` if invalid. */
    private fun parseBareJid(raw: String): BareJid? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return try {
            JidCreate.bareFrom(trimmed)
        } catch (e: XmppStringprepException) {
            logger.warn("Ignoring malformed jid attribute on <join> '{}': {}", trimmed, e.message)
            null
        }
    }

    /** Singleton instance and logger for [MixJoinElementProvider]. */
    companion object {
        /** Reusable stateless provider instance. */
        val INSTANCE: MixJoinElementProvider = MixJoinElementProvider()

        private val logger = LoggerFactory.getLogger(MixJoinElementProvider::class.java)
    }
}

/** XEP-0369 `<leave xmlns="urn:xmpp:mix:core:1"/>` element used inside XEP-0405 `<client-leave/>` or standalone. */
object MixLeaveElement : ExtensionElement {
    /** XML element name. */
    const val ELEMENT: String = "leave"

    /** XML namespace (`urn:xmpp:mix:core:1`). */
    const val NAMESPACE: String = MixNodes.CORE_NAMESPACE

    /** Qualified XML name of `<leave xmlns="urn:xmpp:mix:core:1"/>`. */
    val QNAME: QName = QName(NAMESPACE, ELEMENT)

    override fun getElementName(): String = ELEMENT

    override fun getNamespace(): String = NAMESPACE

    override fun toXML(xmlEnvironment: XmlEnvironment?): XmlStringBuilder = XmlStringBuilder(this).closeEmptyElement()
}

/** Smack [ExtensionElementProvider] for [MixLeaveElement] (`<leave xmlns="urn:xmpp:mix:core:1"/>`). */
class MixLeaveElementProvider : ExtensionElementProvider<MixLeaveElement>() {
    override fun parse(
        parser: XmlPullParser,
        initialDepth: Int,
        xmlEnvironment: XmlEnvironment?,
        jxmppContext: JxmppContext?,
    ): MixLeaveElement = MixLeaveElement

    /** Singleton instance for [MixLeaveElementProvider]. */
    companion object {
        /** Reusable stateless provider instance. */
        val INSTANCE: MixLeaveElementProvider = MixLeaveElementProvider()
    }
}
