package team.elrant.bubbles.xmpp

import org.minidns.dnsname.DnsName
import org.minidns.record.SRV
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Endpoint discovery: which SRV records are used, and in what order. */
class XmppEndpointsTest {
    /** An SRV record for [target]. */
    private fun srv(priority: Int, weight: Int, port: Int, target: String) =
        SRV(priority, weight, port, DnsName.from(target))

    /** A zone with two equal-priority records, one of weight 1 and one of weight 9. */
    private fun lightAndHeavy() = mapOf(
        "_xmpps-client._tcp.example.org" to listOf(
            srv(10, 1, 443, "light.example.org"),
            srv(10, 9, 443, "heavy.example.org"),
        ),
    )

    /** Endpoints over a fake DNS zone that answers only the names in [zone]. */
    private fun endpoints(zone: Map<String, List<SRV>>, random: Random = Random(1)) =
        XmppEndpoints({ name -> zone[name].orEmpty() }, random)

    /** Direct TLS comes before STARTTLS even when the STARTTLS record has the better priority. */
    @Test
    fun directTlsComesFirst() {
        val found = endpoints(
            mapOf(
                "_xmpp-client._tcp.example.org" to listOf(srv(1, 0, 5222, "plain.example.org")),
                "_xmpps-client._tcp.example.org" to listOf(srv(50, 0, 443, "tls.example.org")),
            ),
        ).discover("example.org")
        assertEquals(listOf(XmppEndpoint("tls.example.org", 443, TlsMode.DIRECT)), found)
    }

    /** Lower priority numbers are tried first. */
    @Test
    fun ordersByPriority() {
        val found = endpoints(
            mapOf(
                "_xmpps-client._tcp.example.org" to listOf(
                    srv(20, 0, 443, "b.example.org"),
                    srv(10, 0, 443, "a.example.org"),
                    srv(30, 0, 443, "c.example.org"),
                ),
            ),
        ).discover("example.org")
        assertEquals(listOf("a.example.org", "b.example.org", "c.example.org"), found.map { it.host })
    }

    /** Within a priority the order follows the weights; the draw is fixed here so the result can be checked. */
    @Test
    fun weightedChoiceFollowsTheDraw() {
        val zone = lightAndHeavy()
        // The draw is in 0 until 10; draws below 1 pick the weight-1 record and the rest pick the weight-9 one.

        /** The host that comes first when the weighted draw is [draw]. */
        fun firstFor(draw: Int): String {
            val random = object : Random() {
                /** Returns [draw] for the weighted draw and 0 for anything else. */
                override fun nextInt(bound: Int) = if (bound == 10) draw else 0
            }
            return endpoints(zone, random).discover("example.org").first().host
        }

        assertEquals("light.example.org", firstFor(0))
        assertEquals("heavy.example.org", firstFor(1))
        assertEquals("heavy.example.org", firstFor(9))
    }

    /** Over many draws a record is first about as often as its share of the weight says. */
    @Test
    fun weightsSetHowOftenFirst() {
        val zone = lightAndHeavy()
        val found = endpoints(zone, Random(7))
        val heavyFirst = (1..2000).count { found.discover("example.org").first().host == "heavy.example.org" }
        assertTrue(heavyFirst in 1700..1900, "heavy was first $heavyFirst times of 2000")
    }

    /** A "." target means the service is not offered, so such a record is skipped. */
    @Test
    fun dotTargetIsSkipped() {
        val found = endpoints(
            mapOf(
                "_xmpps-client._tcp.example.org" to listOf(srv(10, 0, 0, ".")),
                "_xmpp-client._tcp.example.org" to listOf(srv(10, 0, 5222, "plain.example.org")),
            ),
        ).discover("example.org")
        assertEquals(listOf(XmppEndpoint("plain.example.org", 5222, TlsMode.STARTTLS)), found)
    }

    /** Without xmpps records the STARTTLS records are used. */
    @Test
    fun fallsBackToStartTlsRecords() {
        val found = endpoints(
            mapOf("_xmpp-client._tcp.example.org" to listOf(srv(10, 0, 5222, "plain.example.org"))),
        ).discover("example.org")
        assertEquals(listOf(XmppEndpoint("plain.example.org", 5222, TlsMode.STARTTLS)), found)
    }

    /** Without any records the domain itself is tried on the standard port. */
    @Test
    fun fallsBackToTheDomain() {
        assertEquals(
            listOf(XmppEndpoint("example.org", 5222, TlsMode.STARTTLS)),
            endpoints(emptyMap()).discover("example.org"),
        )
    }
}
