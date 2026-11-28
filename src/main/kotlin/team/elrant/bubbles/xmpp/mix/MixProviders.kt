package team.elrant.bubbles.xmpp.mix

import org.jivesoftware.smack.provider.ProviderManager
import org.jivesoftware.smackx.sid.element.OriginIdElement
import org.jivesoftware.smackx.sid.element.StanzaIdElement
import org.jivesoftware.smackx.sid.provider.OriginIdProvider
import org.jivesoftware.smackx.sid.provider.StanzaIdProvider

/**
 * Registers Smack extension and IQ providers for MIX (`urn:xmpp:mix:core:1`), MIX-PAM (`urn:xmpp:mix:pam:2`),
 * XEP-0421 (`urn:xmpp:occupant-id:0`), and XEP-0359 (`urn:xmpp:sid:0`).
 */
object MixProviders {
    /**
     * Registers all MIX-related providers with Smack's global [ProviderManager]. Safe to call repeatedly.
     *
     * XEP-0359 providers are normally loaded by Smack's `experimental.providers` resource; registering them here
     * ensures XML parsing also works in isolated unit tests before a connection initialises Smack.
     */
    fun register() {
        ProviderManager.addExtensionProvider(
            MixMessageElement.ELEMENT,
            MixMessageElement.NAMESPACE,
            MixMessageElementProvider.INSTANCE,
        )
        ProviderManager.addExtensionProvider(
            MixJoinElement.ELEMENT,
            MixJoinElement.NAMESPACE,
            MixJoinElementProvider.INSTANCE,
        )
        ProviderManager.addExtensionProvider(
            MixLeaveElement.ELEMENT,
            MixLeaveElement.NAMESPACE,
            MixLeaveElementProvider.INSTANCE,
        )
        ProviderManager.addExtensionProvider(
            OccupantIdElement.ELEMENT,
            OccupantIdElement.NAMESPACE,
            OccupantIdProvider.INSTANCE,
        )
        ProviderManager.addIQProvider(
            MixClientJoinIq.ELEMENT,
            MixClientJoinIq.NAMESPACE,
            MixClientJoinIqProvider.INSTANCE,
        )
        ProviderManager.addIQProvider(
            MixClientLeaveIq.ELEMENT,
            MixClientLeaveIq.NAMESPACE,
            MixClientLeaveIqProvider.INSTANCE,
        )
        if (ProviderManager.getExtensionProvider(StanzaIdElement.ELEMENT, StanzaIdElement.NAMESPACE) == null) {
            ProviderManager.addExtensionProvider(
                StanzaIdElement.ELEMENT,
                StanzaIdElement.NAMESPACE,
                StanzaIdProvider.INSTANCE,
            )
        }
        if (ProviderManager.getExtensionProvider(OriginIdElement.ELEMENT, OriginIdElement.NAMESPACE) == null) {
            ProviderManager.addExtensionProvider(
                OriginIdElement.ELEMENT,
                OriginIdElement.NAMESPACE,
                OriginIdProvider.INSTANCE,
            )
        }
    }
}
