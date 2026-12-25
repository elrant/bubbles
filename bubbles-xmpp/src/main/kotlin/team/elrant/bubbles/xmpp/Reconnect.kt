package team.elrant.bubbles.xmpp

import org.jivesoftware.smack.AbstractXMPPConnection
import org.jivesoftware.smack.ConnectionListener
import org.jivesoftware.smack.SmackException
import org.jivesoftware.smack.XMPPConnection
import org.jivesoftware.smack.XMPPException
import org.jivesoftware.smack.packet.StreamError
import org.jivesoftware.smack.sasl.SASLErrorException
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import kotlin.concurrent.thread

/** The wait before the first attempt. */
private const val FIRST_DELAY_MS = 2_000L

/** The longest wait between attempts. */
private const val MAX_DELAY_MS = 60_000L

/** Doublings of [FIRST_DELAY_MS] after which [MAX_DELAY_MS] is reached anyway. */
private const val MAX_DOUBLINGS = 5

/** How long to wait before reconnect attempt number [attempt], from 0: doubling from 2 seconds up to a minute. */
internal fun backoffMillis(attempt: Int): Long = minOf(FIRST_DELAY_MS shl minOf(attempt, MAX_DOUBLINGS), MAX_DELAY_MS)

/**
 * Brings a signed-in connection back after it drops, until [stop].
 *
 * The same connection object is connected and logged in again, so the listeners registered on it stay. Smack resumes
 * the old stream where the server allows it (XEP-0198). It gives up when the server rejects the password, and does not
 * start when the server closed the stream because another client took our resource.
 *
 * @param delayMillis the wait before each attempt.
 * @param onNewSession invoked after a reconnect that could not resume: per-session state has to be set up again.
 */
internal class Reconnect(private val delayMillis: (attempt: Int) -> Long, private val onNewSession: () -> Unit) {
    @Volatile
    private var stopped = false

    /** Whether the latest login resumed the previous stream. */
    @Volatile
    private var resumed = false

    /** The thread making attempts, `null` while there is nothing to do. */
    private var worker: Thread? = null

    /** Reconnects [conn], which must be logged in, whenever it closes with an error. */
    fun watch(conn: AbstractXMPPConnection) {
        conn.addConnectionListener(object : ConnectionListener {
            /** Remembers whether the stream was resumed. */
            override fun authenticated(connection: XMPPConnection, resumed: Boolean) {
                this@Reconnect.resumed = resumed
            }

            /** Starts reconnecting, unless the server dropped us for another client. */
            override fun connectionClosedOnError(e: Exception) {
                val conflict = e is XMPPException.StreamErrorException &&
                    e.streamError.condition == StreamError.Condition.conflict
                if (conflict) logger.warn("Signed out by the server: another client uses our resource") else start(conn)
            }
        })
    }

    /** Ends any attempts for good. Call before disconnecting on purpose. */
    @Synchronized
    fun stop() {
        stopped = true
        worker?.interrupt()
    }

    /** Starts the worker, unless one is running or we were stopped. */
    @Synchronized
    private fun start(conn: AbstractXMPPConnection) {
        if (stopped || worker != null) return
        worker = thread(name = "bubbles-reconnect", isDaemon = true) { run(conn) }
    }

    /** Tries until [conn] is logged in again or [stop] is called. */
    private fun run(conn: AbstractXMPPConnection) {
        var attempt = 0
        try {
            while (!stopped) {
                Thread.sleep(delayMillis(attempt++))
                if (attemptOnce(conn)) {
                    attempt = 0
                    // It may have dropped again already, while start() still saw this thread.
                    if (finishIfConnected(conn)) return
                }
            }
        } catch (_: InterruptedException) {
            logger.debug("Reconnecting stopped")
        }
    }

    /** Connects and logs in once; `true` if that worked. */
    private fun attemptOnce(conn: AbstractXMPPConnection): Boolean = try {
        if (!conn.isConnected) conn.connect()
        if (!conn.isAuthenticated) conn.login()
        // stop() may have come in while we were logging in.
        if (stopped) {
            conn.disconnect()
        } else {
            logger.info("Reconnected, {}", if (resumed) "stream resumed" else "new session")
            if (!resumed) onNewSession()
        }
        true
    } catch (e: SASLErrorException) {
        loginRefused(e)
    } catch (e: SmackException) {
        failed(e)
    } catch (e: XMPPException) {
        failed(e)
    } catch (e: IOException) {
        failed(e)
    }

    /** Gives up if the server rejected the password; other SASL conditions can pass with time. */
    private fun loginRefused(cause: SASLErrorException): Boolean {
        // The message ends with the SASL condition.
        if ("not-authorized" !in cause.message.orEmpty()) return failed(cause)
        logger.error("The server rejected the password; not reconnecting")
        stop()
        return false
    }

    /** Logs a failed attempt. */
    private fun failed(cause: Exception): Boolean {
        logger.warn("Could not reconnect: {}", cause.message)
        return false
    }

    /** Lets the worker end if [conn] is still logged in (or we were stopped). */
    @Synchronized
    private fun finishIfConnected(conn: AbstractXMPPConnection): Boolean {
        if (!conn.isAuthenticated && !stopped) return false
        worker = null
        return true
    }

    /** Keeps reconnect diagnostics together. */
    private companion object {
        /** Reports attempts and why they stop. */
        val logger: Logger = LoggerFactory.getLogger(Reconnect::class.java)
    }
}
