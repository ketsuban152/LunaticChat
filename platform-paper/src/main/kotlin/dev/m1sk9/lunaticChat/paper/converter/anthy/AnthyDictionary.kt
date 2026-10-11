package dev.m1sk9.lunaticChat.paper.converter.anthy

import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.logging.Logger

/**
 * The anthy dictionary that ships inside the plugin jar.
 *
 * The file is ~23 MB. That is large for a jar, but it is what makes `engine: "anthy"` work on a
 * fresh install without an administrator fetching a file by hand, so the build packages it and
 * this puts it where the engine expects it: the path named by
 * `features.japaneseConversion.anthy.dictionary`, relative to the plugin data folder.
 *
 * An existing file is left alone. A server that replaced it with its own dictionary (a different
 * word list, a rebuilt one) must not have that work overwritten by an upgrade, so extraction only
 * happens when the file is absent.
 */
internal object AnthyDictionary {
    /** Where the dictionary sits inside the jar; matches platform-paper/build.gradle.kts. */
    const val RESOURCE: String = "/anthy/anthy.dic"

    /** The dictionary bundled with the plugin, or null when there is none (e.g. a bare classpath). */
    fun bundled(): InputStream? = AnthyDictionary::class.java.getResourceAsStream(RESOURCE)

    /**
     * Extracts the bundled dictionary to [target] unless a file is already there.
     *
     * The copy goes through a temporary file in the same directory and is then moved into place,
     * so a crash mid-copy cannot leave a half-written dictionary that the engine would fail to
     * load on the next start.
     *
     * @return [target], so callers can hand the result straight to the engine.
     */
    fun ensurePresent(
        target: Path,
        logger: Logger,
    ): Path {
        if (Files.isRegularFile(target)) return target

        val source = bundled()
        if (source == null) {
            logger.warning("No bundled anthy dictionary in the jar, and none at $target")
            return target
        }

        target.parent?.let { Files.createDirectories(it) }
        val temporary = Files.createTempFile(target.parent, "anthy-", ".dic.part")
        try {
            val bytes = source.use { input -> Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING) }
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
            logger.info("Extracted the bundled anthy dictionary to $target ($bytes bytes)")
        } finally {
            Files.deleteIfExists(temporary)
        }
        return target
    }
}
