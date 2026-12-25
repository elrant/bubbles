package team.elrant.bubbles.xmpp

import org.jivesoftware.smack.ConnectionConfiguration
import org.jivesoftware.smack.util.DNSUtil
import org.jivesoftware.smack.util.dns.minidns.MiniDnsResolver
import org.minidns.dnsname.DnsName
import org.minidns.record.SRV
import java.util.Random

/** How an endpoint secures its connection. */
internal enum class TlsMode {
    /** TLS starts as the connection opens (XEP-0368). */
    DIRECT,

    /** The stream opens in plain text and TLS is negotiated on it (RFC 6120). */
    STARTTLS,
}

/**
 * One place to connect to for an account.
 *
 * @property host the name to connect to; for SRV results this is the record's target, not the account's domain.
 * @property port the TCP port.
 * @property tlsMode how the connection is secured.
 */
internal data class XmppEndpoint(val host: String, val port: Int, val tlsMode: TlsMode)

/**
 * Finds the endpoints of an account's domain, best first.
 *
 * Direct-TLS records (`_xmpps-client`) come before STARTTLS ones (`_xmpp-client`): XEP-0368 lets a client prefer either
 * kind, and hru serves direct TLS on 443. Records of one kind are ordered as RFC 2782 says: lower priority first, and
 * within a priority a weighted random order. A domain with no usable records at all is tried on port 5222.
 *
 * @param lookup the SRV records of a name such as `_xmpps-client._tcp.example.org`, without a trailing dot.
 * @param random picks among records of equal priority; replaced in tests to make the order predictable.
 */
internal class XmppEndpoints(private val lookup: (String) -> Collection<SRV>, private val random: Random = Random()) {
    /**
     * The endpoints of [domain] in the order they should be tried, never empty: direct TLS if the domain publishes any
     * usable `_xmpps-client` record, otherwise STARTTLS from `_xmpp-client`, otherwise [domain] itself on port 5222.
     */
    fun discover(domain: String): List<XmppEndpoint> {
        val direct = ordered("$DIRECT_TLS_SRV.$domain", TlsMode.DIRECT)
        if (direct.isNotEmpty()) return direct
        val startTls = ordered("$STARTTLS_SRV.$domain", TlsMode.STARTTLS)
        return startTls.ifEmpty { listOf(XmppEndpoint(domain, DEFAULT_STARTTLS_PORT, TlsMode.STARTTLS)) }
    }

    /**
     * The records of [name] as endpoints of [mode]. A record whose target is "." says the service is not available
     * (RFC 2782), so it is left out.
     */
    private fun ordered(name: String, mode: TlsMode): List<XmppEndpoint> {
        val records = lookup(name).filter { it.target.toString().trimEnd('.').isNotEmpty() }
        return records.asSequence().map { it.priority }.distinct().sorted().flatMap { priority ->
            weightedOrder(records.filter { it.priority == priority })
        }.map { XmppEndpoint(it.target.toString().trimEnd('.'), it.port, mode) }.toList()
    }

    /** [group] in a random order in which a record's chance of coming first is its share of the total weight. */
    private fun weightedOrder(group: List<SRV>): List<SRV> {
        val remaining = group.toMutableList()
        val result = mutableListOf<SRV>()
        while (remaining.isNotEmpty()) {
            val total = remaining.sumOf { it.weight }
            // Without any weight RFC 2782 leaves the order open; a uniform draw is as good as any.
            val chosen = if (total == 0) {
                remaining[random.nextInt(remaining.size)]
            } else {
                var draw = random.nextInt(total)
                remaining.first { record ->
                    draw -= record.weight
                    draw < 0
                }
            }
            result += chosen
            remaining -= chosen
        }
        return result
    }

    /** The SRV names and the fallback port. */
    companion object {
        /** SRV service and protocol of direct-TLS client endpoints (XEP-0368). */
        private const val DIRECT_TLS_SRV = "_xmpps-client._tcp"

        /** SRV service and protocol of STARTTLS client endpoints (RFC 6120). */
        private const val STARTTLS_SRV = "_xmpp-client._tcp"

        /** The port RFC 6120 assigns to client connections. */
        private const val DEFAULT_STARTTLS_PORT = 5222

        /**
         * Endpoints found through Smack's MiniDNS resolver. Smack does not register one by itself in a fat jar, so this
         * installs it unless another resolver is already set.
         */
        fun system(): XmppEndpoints {
            if (DNSUtil.getDNSResolver() == null) DNSUtil.setDNSResolver(MiniDnsResolver.getInstance())
            return XmppEndpoints({ name ->
                DNSUtil.getDNSResolver()
                    ?.lookupSrvRecords(DnsName.from(name), mutableListOf(), ConnectionConfiguration.DnssecMode.disabled)
                    .orEmpty()
            })
        }
    }
}
