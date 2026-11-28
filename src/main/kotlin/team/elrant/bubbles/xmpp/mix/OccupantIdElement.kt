package team.elrant.bubbles.xmpp.mix

import org.jivesoftware.smack.packet.ExtensionElement
import org.jivesoftware.smack.packet.Message
import org.jivesoftware.smack.packet.XmlEnvironment
import org.jivesoftware.smack.parsing.SmackParsingException
import org.jivesoftware.smack.provider.ExtensionElementProvider
import org.jivesoftware.smack.util.XmlStringBuilder
import org.jivesoftware.smack.xml.XmlPullParser
import org.jxmpp.JxmppContext
import javax.xml.namespace.QName

/**
 * XEP-0421 `<occupant-id xmlns="urn:xmpp:occupant-id:0" id="..."/>` extension identifying a sender within a channel.
 *
 * @property id stable opaque identifier assigned to the sender for this channel.
 */
data class OccupantIdElement(val id: String) : ExtensionElement {
    init {
        require(id.isNotBlank()) { "occupant-id must not be blank" }
    }

    override fun getElementName(): String = ELEMENT

    override fun getNamespace(): String = NAMESPACE

    override fun toXML(xmlEnvironment: XmlEnvironment?): XmlStringBuilder =
        XmlStringBuilder(this).attribute(ATTR_ID, id).closeEmptyElement()

    /** Constants and lookup helpers for [OccupantIdElement]. */
    companion object {
        /** XML element name. */
        const val ELEMENT: String = "occupant-id"

        /** XML namespace (`urn:xmpp:occupant-id:0`). */
        const val NAMESPACE: String = MixNodes.OCCUPANT_ID_NAMESPACE

        /** Attribute name carrying the occupant identifier. */
        const val ATTR_ID: String = "id"

        /** Qualified XML name of `<occupant-id xmlns="urn:xmpp:occupant-id:0"/>`. */
        val QNAME: QName = QName(NAMESPACE, ELEMENT)

        /** Returns the [OccupantIdElement] attached to [message], or `null` if absent. */
        fun from(message: Message): OccupantIdElement? = message.getExtension(OccupantIdElement::class.java)
    }
}

/** Smack [ExtensionElementProvider] for [OccupantIdElement] (`<occupant-id xmlns="urn:xmpp:occupant-id:0"/>`). */
class OccupantIdProvider : ExtensionElementProvider<OccupantIdElement>() {
    override fun parse(
        parser: XmlPullParser,
        initialDepth: Int,
        xmlEnvironment: XmlEnvironment?,
        jxmppContext: JxmppContext?,
    ): OccupantIdElement {
        val id = parser.getAttributeValue(null, OccupantIdElement.ATTR_ID)
        if (id.isNullOrBlank()) {
            throw SmackParsingException.RequiredAttributeMissingException(OccupantIdElement.ATTR_ID)
        }
        return OccupantIdElement(id)
    }

    /** Singleton instance for [OccupantIdProvider]. */
    companion object {
        /** Reusable stateless provider instance. */
        val INSTANCE: OccupantIdProvider = OccupantIdProvider()
    }
}
