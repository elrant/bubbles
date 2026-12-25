package team.elrant.bubbles.store

import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/** The operating systems that differ in where files and secrets go. */
enum class Os {
    Linux,
    Windows,
    MacOs,
    ;

    companion object {
        /** The system this process runs on; anything unknown is treated as Linux. */
        val current: Os = named(System.getProperty("os.name"))

        /** The system that Java calls [name] in `os.name`. */
        fun named(name: String): Os = when {
            name.startsWith("Windows") -> Windows
            name.startsWith("Mac") -> MacOs
            else -> Linux
        }
    }
}

/**
 * Where the app keeps its files, following the conventions of [os].
 *
 * @param os the system whose conventions to follow.
 * @param environment looks up an environment variable; blank values count as unset.
 * @param home the user's home directory.
 */
class AppDirectories(private val os: Os, private val environment: (String) -> String?, private val home: Path) {
    /** Settings and the remembered address. */
    val config: Path
        get() = when (os) {
            Os.Linux -> base("XDG_CONFIG_HOME", ".config").resolve(UNIX_NAME)
            Os.Windows -> base("APPDATA", "AppData/Roaming").resolve(NAME)
            Os.MacOs -> home.resolve("Library/Application Support").resolve(NAME)
        }

    /**
     * Each account's encrypted database and the key copies that go with it. Kept apart from [config] on Windows,
     * where the latter roams between machines. Earlier versions on Linux kept it in `data` under [config]; while
     * that directory exists it stays in use, so no database has to be moved.
     */
    val data: Path
        get() = when (os) {
            Os.Linux -> config.resolve("data").takeIf(Files::isDirectory)
                ?: base("XDG_DATA_HOME", ".local/share").resolve(UNIX_NAME)

            Os.Windows -> base("LOCALAPPDATA", "AppData/Local").resolve(NAME)

            Os.MacOs -> config
        }

    /** Files that can be thrown away. */
    val cache: Path
        get() = when (os) {
            Os.Linux -> base("XDG_CACHE_HOME", ".cache").resolve(UNIX_NAME)
            Os.Windows -> data.resolve("Cache")
            Os.MacOs -> home.resolve("Library/Caches").resolve(NAME)
        }

    /** The per-account lock files: in the runtime directory where there is one. */
    val locks: Path
        get() {
            val runtime = if (os == Os.Linux) variable("XDG_RUNTIME_DIR") else null
            return (runtime?.let { Path.of(it, UNIX_NAME) } ?: cache).resolve("locks")
        }

    private fun variable(name: String): String? = environment(name)?.takeIf { it.isNotBlank() }

    private fun base(name: String, fallback: String): Path = variable(name)?.let(Path::of) ?: home.resolve(fallback)

    companion object {
        private const val NAME = "Bubbles"
        private const val UNIX_NAME = "bubbles"
        private val logger = LoggerFactory.getLogger(AppDirectories::class.java)

        /** The directories of the user running this process. */
        val current = AppDirectories(Os.current, System::getenv, Path.of(System.getProperty("user.home")))

        /**
         * Creates [directory] and its missing parents, readable by the user only where the file system has POSIX
         * permissions. Existing directories are left as they are. Throws [IOException] if that fails.
         */
        fun createPrivate(directory: Path) {
            if (Files.isDirectory(directory)) return
            if ("posix" in directory.fileSystem.supportedFileAttributeViews()) {
                val ownerOnly = PosixFilePermissions.fromString("rwx------")
                Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(ownerOnly))
            } else {
                logger.debug("No POSIX permissions for {}", directory)
                Files.createDirectories(directory)
            }
        }
    }
}
