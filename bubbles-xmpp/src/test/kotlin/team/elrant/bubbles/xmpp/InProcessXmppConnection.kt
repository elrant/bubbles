package team.elrant.bubbles.xmpp

import org.jivesoftware.smack.AbstractXMPPConnection
import org.jivesoftware.smack.ConnectionConfiguration
import org.jivesoftware.smack.packet.IQ
import org.jivesoftware.smack.packet.Message
import org.jivesoftware.smack.packet.Presence
import org.jivesoftware.smack.packet.Stanza
import org.jivesoftware.smack.packet.TopLevelStreamElement
import org.jivesoftware.smack.packet.XmlEnvironment
import org.jivesoftware.smack.roster.packet.RosterPacket
import org.jivesoftware.smack.util.PacketParserUtils
import org.jivesoftware.smackx.disco.packet.DiscoverInfo
import org.jivesoftware.smackx.disco.packet.DiscoverItems
import org.jivesoftware.smackx.pubsub.NodeExtension
import org.jivesoftware.smackx.pubsub.PubSubElementType
import org.jivesoftware.smackx.pubsub.PublishItem
import org.jivesoftware.smackx.pubsub.packet.PubSub
import org.jxmpp.jid.BareJid
import org.jxmpp.jid.impl.JidCreate
import org.jxmpp.jid.parts.Resourcepart
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue

/** Runs Smack's normal collectors and listeners without a socket, TLS negotiation or SASL exchange. */
internal class InProcessXmppConnection(
    configuration: ConnectionConfiguration,
    private val server: InProcessXmppServer,
    var connectFailure: IOException? = null,
) : AbstractXMPPConnection(configuration) {
    /** Records which parts of the transport lifecycle the caller invoked. */
    val lifecycle = mutableListOf<String>()

    /** Messages sent by the caller, available to the peer for decryption or delivery. */
    val sentMessages = LinkedBlockingQueue<Message>()

    /** Presences sent by the caller. */
    val sentPresences = LinkedBlockingQueue<Presence>()

    /** Breaks the link the way a network error does. */
    fun drop() = notifyConnectionError(IOException("Link dropped by test"))

    /** Opens the dummy transport. */
    override fun connectInternal() {
        lifecycle.add("connect")
        connectFailure?.let { throw it }
        connected = true
    }

    /** Checks fixture credentials and reports the bound JID to the real Smack managers. */
    override fun loginInternal(username: String, password: String, resource: Resourcepart) {
        lifecycle.add("login")
        if (password != "test-password") throw IOException("Credentials rejected by test transport")
        user = JidCreate.entityFullFrom("$username@$xmppServiceDomain/$resource")
        afterSuccessfulLogin(false)
    }

    /** Returns a loopback address since there is no socket. */
    override fun getLocalAddress(): InetAddress = InetAddress.getLoopbackAddress()

    /** Stands in for a transport that has already negotiated TLS. */
    override fun isSecureConnection(): Boolean = true

    /** Leaves compression disabled. */
    override fun isUsingCompression(): Boolean = false

    /** Hands outgoing requests to the fixture server and exposes outgoing chat messages to tests. */
    override fun sendInternal(element: TopLevelStreamElement) {
        when (element) {
            is IQ -> if (element.isRequestIQ) server.answer(element, getUser().asBareJid(), this)
            is Message -> sentMessages.add(element)
            is Presence -> sentPresences.add(element)
        }
    }

    /** Smack's async sends use the same in-process channel. */
    override fun sendNonBlockingInternal(element: TopLevelStreamElement) = sendInternal(element)

    /** Stops the fixture transport immediately. */
    override fun instantShutdown() = shutdown()

    /** Clears the transport and authentication flags. */
    override fun shutdown() {
        authenticated = false
        connected = false
    }

    /** Parses a server reply using Smack's registered providers. */
    fun receive(xml: String) = receive(
        PacketParserUtils.parseStanza(PacketParserUtils.getParserFor(xml), XmlEnvironment.EMPTY, jxmppContext),
    )

    /** Passes a server stanza through Smack's collectors and listeners. */
    fun receive(stanza: Stanza) = processStanza(stanza)
}

/** Serves a roster and stores PEP items so two real OMEMO managers can exchange bundles and device lists. */
internal class InProcessXmppServer(private val contact: BareJid) {
    /** Stores only the latest published item for each account and node, as used by OMEMO. */
    private val items = ConcurrentHashMap<Pair<BareJid, String>, String>()

    /** Responds only to the IQs used in these tests. Unexpected requests fail the test. */
    fun answer(request: IQ, sender: BareJid, connection: InProcessXmppConnection) {
        val owner = request.to?.asBareJid() ?: sender
        val payload = when (request) {
            is DiscoverInfo -> discovery(request.node)
            is DiscoverItems -> "<query xmlns='http://jabber.org/protocol/disco#items'/>"
            is PubSub -> pubsub(request, owner)
            is RosterPacket -> roster()
            else -> error("Unexpected IQ: ${request.toXML()}")
        }
        if (payload == null) {
            connection.receive(IQ.createResultIQ(request))
        } else {
            val from = request.to?.let { " from='$it'" }.orEmpty()
            connection.receive("<iq type='result' id='${request.stanzaId}'$from>$payload</iq>")
        }
    }

    /** The domain advertises no optional features. Account nodes support item lookup as leaf nodes. */
    private fun discovery(node: String?): String = if (node == null) {
        "<query xmlns='http://jabber.org/protocol/disco#info'/>"
    } else {
        "<query xmlns='http://jabber.org/protocol/disco#info' node='$node'>" +
            "<identity category='pubsub' type='leaf'/></query>"
    }

    /** Supplies the initial roster used by ConnectedUser. */
    private fun roster(): String = "<query xmlns='jabber:iq:roster'>" +
        "<item jid='$contact' name='Peer' subscription='both'><group>Friends</group></item></query>"

    /** Saves published bundles and returns them when the other peer requests the node. */
    private fun pubsub(request: PubSub, owner: BareJid): String? {
        val publish = request.getExtension<PublishItem<*>>(PubSubElementType.PUBLISH)
        if (publish != null) {
            val item = publish.toXML().toString().substringAfter('>').substringBeforeLast("</publish>")
            items[owner to publish.node] = item
            return null
        }
        val lookup = checkNotNull(request.getExtension<NodeExtension>(PubSubElementType.ITEMS))
        val item = items[owner to lookup.node].orEmpty()
        return "<pubsub xmlns='http://jabber.org/protocol/pubsub'><items node='${lookup.node}'>$item</items></pubsub>"
    }
}
