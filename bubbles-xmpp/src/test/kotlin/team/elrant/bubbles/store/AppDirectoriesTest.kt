package team.elrant.bubbles.store

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Tests of [AppDirectories], for every system from any one. */
class AppDirectoriesTest {
    @TempDir
    lateinit var home: Path

    private fun directories(os: Os, environment: Map<String, String> = emptyMap()) =
        AppDirectories(os, environment::get, home)

    private fun assertLayout(directories: AppDirectories, config: String, data: String, cache: String) {
        assertEquals(home.resolve(config), directories.config)
        assertEquals(home.resolve(data), directories.data)
        assertEquals(home.resolve(cache), directories.cache)
    }

    @Test
    fun `Linux defaults`() {
        val blank = mapOf("XDG_CONFIG_HOME" to "", "XDG_DATA_HOME" to " ", "XDG_RUNTIME_DIR" to "")
        for (environment in listOf(emptyMap(), blank)) {
            val directories = directories(Os.Linux, environment)
            assertLayout(directories, ".config/bubbles", ".local/share/bubbles", ".cache/bubbles")
            assertEquals(home.resolve(".cache/bubbles/locks"), directories.locks)
        }
    }

    @Test
    fun `Linux follows XDG variables`() {
        val environment = listOf("CONFIG_HOME", "DATA_HOME", "CACHE_HOME", "RUNTIME_DIR")
            .associate { "XDG_$it" to home.resolve(it).toString() }
        val directories = directories(Os.Linux, environment)
        assertLayout(directories, "CONFIG_HOME/bubbles", "DATA_HOME/bubbles", "CACHE_HOME/bubbles")
        assertEquals(home.resolve("RUNTIME_DIR/bubbles/locks"), directories.locks)
    }

    @Test
    fun `Linux keeps old data directory`() {
        Files.createDirectories(home.resolve(".config/bubbles/data"))
        assertEquals(home.resolve(".config/bubbles/data"), directories(Os.Linux).data)
    }

    @Test
    fun windows() {
        val defaults = directories(Os.Windows)
        assertLayout(defaults, "AppData/Roaming/Bubbles", "AppData/Local/Bubbles", "AppData/Local/Bubbles/Cache")
        assertEquals(home.resolve("AppData/Local/Bubbles/Cache/locks"), defaults.locks)
        val environment = listOf("APPDATA" to "r", "LOCALAPPDATA" to "l")
            .associate { (name, directory) -> name to home.resolve(directory).toString() }
        assertLayout(directories(Os.Windows, environment), "r/Bubbles", "l/Bubbles", "l/Bubbles/Cache")
    }

    @Test
    fun macOs() {
        val directories = directories(Os.MacOs)
        val support = "Library/Application Support/Bubbles"
        assertLayout(directories, support, support, "Library/Caches/Bubbles")
        assertEquals(home.resolve("Library/Caches/Bubbles/locks"), directories.locks)
    }

    @Test
    fun `names of systems`() {
        assertEquals(Os.Windows, Os.named("Windows 11"))
        assertEquals(Os.MacOs, Os.named("Mac OS X"))
        assertEquals(Os.Linux, Os.named("Linux"))
    }

    @Test
    fun `directories can be created`() {
        val real = AppDirectories(Os.current, { null }, home)
        for (directory in listOf(real.config, real.data, real.cache, real.locks)) {
            AppDirectories.createPrivate(directory)
            assertTrue(Files.isWritable(directory))
        }
    }
}
