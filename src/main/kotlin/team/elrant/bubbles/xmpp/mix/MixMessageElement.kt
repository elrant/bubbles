package team.elrant.bubbles.xmpp.mix

import org.jivesoftware.smack.packet.ExtensionElement
import org.jivesoftware.smack.packet.Message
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
 * XEP-0369 `<mix xmlns="urn:xmpp:mix:core:1"/>` message extension carrying sender metadata for a MIX channel message.
 *
 * @property jid sender's bare JID when disclosed by the channel; `null` in semi-anonymous channels or when omitted.
 * @property nick sender's channel nickname; `null` when omitted.
 */
data class MixMessageElement(val jid: BareJid? = null, val nick: String? = null) : ExtensionElement {
    override fun getElementName(): String = ELEMENT

    override fun getNamespace(): String = NAMESPACE

    override fun toXML(xmlEnvironment: XmlEnvironment?): XmlStringBuilder {
        val xml = XmlStringBuilder(this)
        if (jid == null && nick == null) {
            xml.closeEmptyElement()
        } else {
            xml.rightAngleBracket()
            xml.optElement(ELEMENT_JID, jid)
            xml.optElement(ELEMENT_NICK, nick)
            xml.closeElement(this)
        }
        return xml
    }

    /** Constants and lookup helpers for [MixMessageElement]. */
    companion object {
        /** XML element name. */
        const val ELEMENT: String = "mix"

        /** XML namespace (`urn:xmpp:mix:core:1`). */
        const val NAMESPACE: String = MixNodes.CORE_NAMESPACE

        /** Child element name for the sender's bare JID. */
        const val ELEMENT_JID: String = "jid"

        /** Child element name for the sender's nickname. */
        const val ELEMENT_NICK: String = "nick"

        /** Qualified XML name of `<mix xmlns="urn:xmpp:mix:core:1"/>`. */
        val QNAME: QName = QName(NAMESPACE, ELEMENT)

        /** Returns the [MixMessageElement] attached to [message], or `null` if absent. */
        fun from(message: Message): MixMessageElement? = message.getExtension(MixMessageElement::class.java)
    }
}

/** Smack [ExtensionElementProvider] for [MixMessageElement] (`<mix xmlns="urn:xmpp:mix:core:1"/>`). */
class MixMessageElementProvider : ExtensionElementProvider<MixMessageElement>() {
    override fun parse(
        parser: XmlPullParser,
        initialDepth: Int,
        xmlEnvironment: XmlEnvironment?,
        jxmppContext: JxmppContext?,
    ): MixMessageElement {
        var jid: BareJid? = null
        var nick: String? = null
        var done = false
        while (!done) {
            when (parser.next()) {
                XmlPullParser.Event.START_ELEMENT -> {
                    when (parser.name) {
                        MixMessageElement.ELEMENT_JID -> jid = parseBareJid(parser.nextText())
                        MixMessageElement.ELEMENT_NICK -> nick = parser.nextText().takeIf { it.isNotEmpty() }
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
        return MixMessageElement(jid = jid, nick = nick)
    }

    /** Parses [raw] as a [BareJid], logging and returning `null` if the channel sent a malformed JID. */
    private fun parseBareJid(raw: String): BareJid? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return try {
            JidCreate.bareFrom(trimmed)
        } catch (e: XmppStringprepException) {
            logger.warn("Ignoring malformed <jid> inside <mix> element '{}': {}", trimmed, e.message)
            null
        }
    }

    /** Singleton instance and logger for [MixMessageElementProvider]. */
    companion object {
        /** Reusable stateless provider instance. */
        val INSTANCE: MixMessageElementProvider = MixMessageElementProvider()

        private val logger = LoggerFactory.getLogger(MixMessageElementProvider::class.java)
    }
}
