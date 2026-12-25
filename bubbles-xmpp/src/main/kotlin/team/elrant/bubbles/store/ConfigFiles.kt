package team.elrant.bubbles.store

import java.nio.file.Path

/** [name] in the app's config directory; see [AppDirectories.config]. */
fun configFile(name: String): Path = AppDirectories.current.config.resolve(name)

/** The directory holding each account's encrypted database and the key copies that go with it. */
fun dataDirectory(): Path = AppDirectories.current.data
