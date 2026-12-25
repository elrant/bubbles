package team.elrant.bubbles.secrets

/** The generic credentials of Windows Credential Manager. Failures are [NativeCallException]s with Win32 codes. */
internal interface CredentialApi {
    /** The secret of the credential [target]. */
    fun read(target: String): ByteArray

    /** Creates or replaces the credential [target]. */
    fun write(target: String, user: String, comment: String, secret: ByteArray)

    /** Deletes the credential [target]. */
    fun delete(target: String)
}

/**
 * Secrets as generic credentials named `Bubbles/<account>/<kind>` in Windows Credential Manager, kept on the local
 * machine for the signed-in Windows user.
 */
internal class WindowsCredentialStore(private val api: CredentialApi) : SecretStore {
    override fun get(account: String, kind: String): ByteArray? = call {
        orIfMissing(null) { api.read(target(account, kind)) }
    }

    override fun put(account: String, kind: String, label: String, secret: ByteArray) {
        if (secret.size > MAX_SECRET_BYTES) {
            throw KeyringException("Credential Manager holds at most $MAX_SECRET_BYTES bytes, not ${secret.size}")
        }
        call { api.write(target(account, kind), account, label, secret) }
    }

    override fun delete(account: String, kind: String) = call {
        orIfMissing(Unit) { api.delete(target(account, kind)) }
    }

    private fun target(account: String, kind: String) = "Bubbles/$account/$kind"

    /** The result of [block], or [missing] if there is no such credential. */
    private fun <T> orIfMissing(missing: T, block: () -> T): T = try {
        block()
    } catch (e: NativeCallException) {
        if (e.code != ERROR_NOT_FOUND) throw e
        missing
    }

    private fun <T> call(block: () -> T): T = try {
        block()
    } catch (e: NativeCallException) {
        val failure = if (e.code == ERROR_NO_SUCH_LOGON_SESSION) SecretFailure.Unavailable else SecretFailure.Failed
        throw KeyringException("Credential Manager call failed with error ${e.code}", e, failure)
    }

    companion object {
        const val MAX_SECRET_BYTES = 2560
        const val ERROR_NOT_FOUND = 1168
        const val ERROR_NO_SUCH_LOGON_SESSION = 1312
    }
}
