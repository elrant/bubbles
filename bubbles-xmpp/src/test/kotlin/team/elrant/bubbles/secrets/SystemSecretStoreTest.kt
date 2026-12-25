package team.elrant.bubbles.secrets

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

/**
 * The contract against the real store of the running system. It writes to the user's own store, and may prompt, so it
 * only runs when `BUBBLES_KEYRING_TESTS` is `true`.
 */
@Tag("platform")
@EnabledIfEnvironmentVariable(named = "BUBBLES_KEYRING_TESTS", matches = "true")
class SystemSecretStoreTest : SecretStoreContract() {
    override fun open(): SecretStore = openSystemSecretStore()
}
