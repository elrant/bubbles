package team.elrant.bubbles.store

import java.nio.file.Path

/** [name] in the app's directory under the XDG config directory, `~/.config` if `XDG_CONFIG_HOME` is unset. */
fun configFile(name: String): Path {
    val configHome = System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }?.let(Path::of)
        ?: Path.of(System.getProperty("user.home"), ".config")
    return configHome.resolve("bubbles").resolve(name)
}

/** The directory holding each account's encrypted database and the key copies that go with it. */
fun dataDirectory(): Path = configFile("data")
