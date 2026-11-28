package team.elrant.bubbles.xmpp.mix

/**
 * XML namespaces and standard pubsub node URIs for XEP-0369 (MIX-CORE), XEP-0405 (MIX-PAM), and XEP-0421 (Occupant ID).
 */
object MixNodes {
    /** XEP-0369 MIX core namespace. */
    const val CORE_NAMESPACE: String = "urn:xmpp:mix:core:1"

    /** XEP-0405 MIX Participant Server Requirements (PAM) namespace. */
    const val PAM_NAMESPACE: String = "urn:xmpp:mix:pam:2"

    /** XEP-0421 anonymous unique occupant identifier namespace. */
    const val OCCUPANT_ID_NAMESPACE: String = "urn:xmpp:occupant-id:0"

    /** Channel message stream node. */
    const val MESSAGES: String = "urn:xmpp:mix:nodes:messages"

    /** Channel participants list node. */
    const val PARTICIPANTS: String = "urn:xmpp:mix:nodes:participants"

    /** Channel metadata/information node. */
    const val INFO: String = "urn:xmpp:mix:nodes:info"

    /** Channel participant JID mapping node. */
    const val JIDMAP: String = "urn:xmpp:mix:nodes:jidmap"

    /** Channel presence node. */
    const val PRESENCE: String = "urn:xmpp:mix:nodes:presence"
}
