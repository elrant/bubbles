package team.elrant.bubbles.xmpp

import org.jivesoftware.smackx.omemo.internal.OmemoDevice
import org.jivesoftware.smackx.omemo.trust.OmemoFingerprint
import org.jivesoftware.smackx.omemo.trust.OmemoTrustCallback
import org.jivesoftware.smackx.omemo.trust.TrustState
import org.slf4j.LoggerFactory
import team.elrant.bubbles.store.Database
import team.elrant.bubbles.store.DatabaseException

/**
 * Remembers which OMEMO devices (by fingerprint) are trusted. A device with no decision yet is trusted on first use,
 * unless [requireApproval] says otherwise, in which case it stays [TrustState.undecided] until a user decides. A
 * device that later shows a different fingerprint is always [TrustState.undecided]. Nothing is encrypted to
 * undecided or untrusted devices. Decisions are kept in the account's [database]; errors are logged and the decisions
 * then only last for this session.
 *
 * @param database where the decisions are kept, in the `omemo_trust` table.
 * @param requireApproval whether unknown devices need approval instead of being trusted on first use; read each time.
 */
internal class DeviceTrust(private val database: Database, private val requireApproval: () -> Boolean) :
    OmemoTrustCallback {
    /** Device (`jid:id`) to its pinned fingerprint and state. */
    private val entries: MutableMap<String, Pinned> = load()

    @Synchronized
    override fun getTrust(device: OmemoDevice, fingerprint: OmemoFingerprint): TrustState {
        val key = key(device)
        val pinned = entries[key]
        return when {
            pinned == null && requireApproval() -> {
                logger.info("OMEMO device {} with fingerprint {} awaits approval", device, fingerprint)
                TrustState.undecided
            }

            pinned == null -> {
                logger.info("Trusting new OMEMO device {} on first use, fingerprint {}", device, fingerprint)
                setTrust(device, fingerprint, TrustState.trusted)
                TrustState.trusted
            }

            pinned.fingerprint != fingerprint.toString() -> {
                logger.warn("OMEMO device {} changed its fingerprint to {}", device, fingerprint)
                TrustState.undecided
            }

            else -> {
                TrustState.valueOf(pinned.state)
            }
        }
    }

    /** The state of [device] with [fingerprint] as last decided, without deciding anything; undecided if unknown. */
    @Synchronized
    fun peek(device: OmemoDevice, fingerprint: OmemoFingerprint): TrustState {
        val pinned = entries[key(device)]
        return if (pinned?.fingerprint == fingerprint.toString()) {
            TrustState.valueOf(pinned.state)
        } else {
            TrustState.undecided
        }
    }

    @Synchronized
    override fun setTrust(device: OmemoDevice, fingerprint: OmemoFingerprint, state: TrustState) {
        entries[key(device)] = Pinned(fingerprint.toString(), state.name)
        try {
            database.update(
                "INSERT INTO omemo_trust (device_jid, device_id, fingerprint, state) VALUES (?, ?, ?, ?) " +
                    "ON CONFLICT (device_jid, device_id) DO UPDATE SET " +
                    "fingerprint = excluded.fingerprint, state = excluded.state",
                device.jid.toString(), device.deviceId, fingerprint.toString(), state.name,
            )
        } catch (e: DatabaseException) {
            logger.warn("Could not save the trust decision for {}: {}", device, e.message)
        }
    }

    private fun key(device: OmemoDevice) = "${device.jid}:${device.deviceId}"

    /** The saved decisions, or none if they can't be read. */
    private fun load(): MutableMap<String, Pinned> = try {
        database.query("SELECT device_jid, device_id, fingerprint, state FROM omemo_trust") {
            "${it.getString(COLUMN_JID)}:${it.getInt(COLUMN_DEVICE)}" to
                Pinned(it.getString(COLUMN_FINGERPRINT), it.getString(COLUMN_STATE))
        }.toMap().toMutableMap()
    } catch (e: DatabaseException) {
        logger.warn("Could not read the trust decisions: {}", e.message)
        mutableMapOf()
    }

    /** A device's pinned fingerprint and its [TrustState] by name. */
    private data class Pinned(val fingerprint: String, val state: String)

    companion object {
        private val logger = LoggerFactory.getLogger(DeviceTrust::class.java)
        private const val COLUMN_JID = 1
        private const val COLUMN_DEVICE = 2
        private const val COLUMN_FINGERPRINT = 3
        private const val COLUMN_STATE = 4
    }
}
