package team.elrant.bubbles.store

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The per-installation XMPP resource. */
class DeviceResourceTest {
    /** Stands in for the config directory. */
    @TempDir
    lateinit var directory: Path

    /** It is created once and reused; another installation gets another one. */
    @Test
    fun keptPerInstallation() {
        val file = directory.resolve("one/resource")
        val first = deviceResource(file)
        assertTrue(Regex("bubbles-[0-9a-f]{8}").matches(first), first)
        assertEquals(first, deviceResource(file))
        assertNotEquals(first, deviceResource(directory.resolve("two/resource")))
    }

    /** An empty or damaged file is replaced. */
    @Test
    fun replacesDamagedFile() {
        val file = directory.resolve("resource")
        for (damaged in listOf("", "meow", "bubbles-not hex")) {
            Files.writeString(file, damaged)
            val created = deviceResource(file)
            assertNotEquals(damaged, created)
            assertEquals(created, Files.readString(file))
        }
    }
}
