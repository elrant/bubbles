package team.elrant.bubbles.xmpp

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import team.elrant.bubbles.store.Database
import team.elrant.bubbles.store.KeyWrap
import team.elrant.bubbles.store.OmemoVault
import java.io.IOException
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Tests that starting OMEMO does not depend on `$XDG_RUNTIME_DIR` when there are no old key files to move: that
 * variable only exists on Linux, and OMEMO must start on Windows and macOS too.
 */
class LegacyOmemoStartupTest {
    @TempDir
    lateinit var directory: Path

    /** The vault as startup builds it, with no old files, and a working directory lookup that always fails. */
    private fun vaultWithoutOldFiles() = OmemoVault(
        "me@example.org",
        vaultFile = directory.resolve("none.vault"),
        legacyDirectory = directory.resolve("none"),
        runtimeDirectoryFor = { throw IOException("XDG_RUNTIME_DIR is not set") },
    )

    /** Building a vault must not look for the working directory, and finding no old files must not need it. */
    @Test
    fun `no old files needs no workdir`() {
        assertFalse(vaultWithoutOldFiles().hasLegacyData())
    }

    /** The same with the real default lookup: on Windows and macOS it would fail, on Linux it never runs. */
    @Test
    fun `defaults build on any system`() {
        val vault = OmemoVault(
            "me@example.org",
            vaultFile = directory.resolve("none.vault"),
            legacyDirectory = directory.resolve("none"),
        )
        assertFalse(vault.hasLegacyData())
    }

    /** Migrating nothing leaves the database empty and does not need the working directory. */
    @Test
    fun `empty migration does nothing`() {
        Database.open(directory.resolve("new.db"), KeyWrap.random()).use { database ->
            LegacyOmemo.migrate("me@example.org", database, vaultWithoutOldFiles())
            assertEquals(0, database.queryInt("SELECT count(*) FROM omemo_own_device"))
        }
    }
}
