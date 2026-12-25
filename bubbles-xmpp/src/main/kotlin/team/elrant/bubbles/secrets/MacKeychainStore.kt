package team.elrant.bubbles.secrets

/** Generic passwords of the user's default keychain. Failures are [NativeCallException]s with `OSStatus` codes. */
internal interface KeychainApi {
    /** The password of the item for [service] and [account]. */
    fun find(service: String, account: String): ByteArray

    /** Creates the item; fails if there already is one. */
    fun add(service: String, account: String, label: String, secret: ByteArray)

    /** Replaces the label and password of an existing item. */
    fun update(service: String, account: String, label: String, secret: ByteArray)

    /** Deletes the item. */
    fun delete(service: String, account: String)
}

/** Secrets as generic passwords in the macOS Keychain, under the service `Bubbles/<kind>`. */
internal class MacKeychainStore(private val api: KeychainApi) : SecretStore {
    override fun get(account: String, kind: String): ByteArray? = call {
        orIfMissing(null) { api.find(service(kind), account) }
    }

    override fun put(account: String, kind: String, label: String, secret: ByteArray) = call {
        try {
            api.add(service(kind), account, label, secret)
        } catch (e: NativeCallException) {
            if (e.code != DUPLICATE_ITEM) throw e
            api.update(service(kind), account, label, secret)
        }
    }

    override fun delete(account: String, kind: String) = call {
        orIfMissing(Unit) { api.delete(service(kind), account) }
    }

    private fun service(kind: String) = "Bubbles/$kind"

    /** The result of [block], or [missing] if there is no such item. */
    private fun <T> orIfMissing(missing: T, block: () -> T): T = try {
        block()
    } catch (e: NativeCallException) {
        if (e.code != ITEM_NOT_FOUND) throw e
        missing
    }

    private fun <T> call(block: () -> T): T = try {
        block()
    } catch (e: NativeCallException) {
        val failure = when (e.code) {
            USER_CANCELED, AUTH_FAILED -> SecretFailure.Dismissed
            NOT_AVAILABLE, NO_DEFAULT_KEYCHAIN, INTERACTION_NOT_ALLOWED -> SecretFailure.Unavailable
            else -> SecretFailure.Failed
        }
        throw KeyringException("Keychain call failed with status ${e.code}", e, failure)
    }

    companion object {
        const val USER_CANCELED = -128
        const val NOT_AVAILABLE = -25_291
        const val AUTH_FAILED = -25_293
        const val DUPLICATE_ITEM = -25_299
        const val ITEM_NOT_FOUND = -25_300
        const val NO_DEFAULT_KEYCHAIN = -25_307
        const val INTERACTION_NOT_ALLOWED = -25_308
    }
}
