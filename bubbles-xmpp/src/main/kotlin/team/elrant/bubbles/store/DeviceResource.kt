package team.elrant.bubbles.store

import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/** What a stored resource looks like; anything else in the file is replaced. */
private val RESOURCE = Regex("bubbles-[0-9a-f]{8}")

/** Reports resource creation and file errors. */
private val logger = LoggerFactory.getLogger("team.elrant.bubbles.store.DeviceResource")

/**
 * The XMPP resource of this installation: `bubbles-` and a random suffix, the same on every sign-in and for every
 * account. Two devices signed in to one account need different ones, or the server drops one of them.
 *
 * It is created in [file] on first use. A missing or damaged file gets a new resource; if the file can't be read or
 * written, the sign-in goes ahead with a resource that isn't kept. Copying the file to another machine makes both use
 * the same resource.
 */
internal fun deviceResource(file: Path = configFile("resource")): String {
    val saved = try {
        if (Files.exists(file)) Files.readString(file).trim() else null
    } catch (e: IOException) {
        logger.warn("Could not read {}: {}", file, e.message)
        null
    }
    if (saved != null && RESOURCE.matches(saved)) return saved
    val created = "bubbles-" + UUID.randomUUID().toString().take(8)
    logger.info("This device signs in as resource {} from now on", created)
    try {
        Files.createDirectories(file.parent)
        Files.writeString(file, created)
    } catch (e: IOException) {
        logger.warn("Could not write {}: {}", file, e.message)
    }
    return created
}
