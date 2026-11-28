package team.elrant.bubbles.xmpp

import org.slf4j.LoggerFactory
import java.security.cert.CertificateParsingException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSession

/** Reports why a certificate was refused. */
private val logger = LoggerFactory.getLogger("team.elrant.bubbles.xmpp.CertificateIdentity")

/** `subjectAltName` type of a DNS name (RFC 5280 GeneralName `dNSName`). */
private const val DNS_NAME = 2

/**
 * Whether the peer's certificate in [session] is for [hostname]: a `dNSName` alternative name equal to it, else the
 * subject's common name. The host the session was made for is ignored, because with SRV it is the record's target and
 * not the account's domain.
 *
 * @param hostname the account's XMPP domain.
 * @param session a session whose handshake has completed.
 */
internal fun verifyCertHostname(hostname: String, session: SSLSession): Boolean = try {
    val cert = session.peerCertificates.firstOrNull() as? X509Certificate
    when {
        cert == null -> false

        cert.subjectAlternativeNames.orEmpty()
            .any { it[0] == DNS_NAME && hostname.equals(it[1] as String, ignoreCase = true) } -> true

        else -> cert.subjectX500Principal.getName("RFC2253").split(",")
            .map { it.trim() }
            .any { it.startsWith("CN=") && hostname.equals(it.removePrefix("CN="), ignoreCase = true) }
    }
} catch (e: SSLPeerUnverifiedException) {
    logger.error("Hostname verification failed, peer is unverified: {}", e.message)
    false
} catch (e: CertificateParsingException) {
    logger.error("Hostname verification failed, unparsable certificate: {}", e.message)
    false
}
