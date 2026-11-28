package team.elrant.bubbles.xmpp

import org.jivesoftware.smack.ConnectionConfiguration
import org.jivesoftware.smack.tcp.XMPPTCPConnectionConfiguration
import org.jxmpp.jid.impl.JidCreate
import javax.net.SocketFactory

/**
 * The settings for signing in as [username] on [domain] through [endpoint].
 *
 * Over STARTTLS Smack upgrades the connection itself, restricted to TLS 1.3 and checked by [verifyCertHostname]. Over
 * direct TLS the socket is secured before Smack sees it (see [DirectTlsSocketFactory]), so Smack's STARTTLS is switched
 * off: XEP-0368 forbids STARTTLS on a direct-TLS connection.
 *
 * @param username the account's local part.
 * @param password the account's password.
 * @param domain the account's XMPP domain, which is also what the certificate is checked against.
 * @param endpoint the host, port and kind of TLS to use.
 * @param resource the resource to bind.
 * @param directTlsSockets makes the socket factory for a direct-TLS endpoint; tests use it to trust a test certificate.
 */
internal fun clientConfiguration(
    username: String,
    password: String,
    domain: String,
    endpoint: XmppEndpoint,
    resource: String,
    directTlsSockets: (String) -> SocketFactory = { DirectTlsSocketFactory(it) },
): XMPPTCPConnectionConfiguration {
    val builder = XMPPTCPConnectionConfiguration.builder()
        .setXmppDomain(JidCreate.domainBareFrom(domain))
        .setHost(endpoint.host)
        .setPort(endpoint.port)
        .setUsernameAndPassword(username, password)
        .setEnabledSSLProtocols(arrayOf(TLS_VERSION))
        .setHostnameVerifier { _, session -> verifyCertHostname(domain, session) }
        .setResource(resource)
    return when (endpoint.tlsMode) {
        TlsMode.STARTTLS -> {
            builder.setSecurityMode(ConnectionConfiguration.SecurityMode.required)
        }

        TlsMode.DIRECT -> {
            builder.setSecurityMode(ConnectionConfiguration.SecurityMode.disabled)
            builder.setSocketFactory(directTlsSockets(domain))
        }
    }.build()
}
