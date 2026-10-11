package dev.m1sk9.lunaticChat.paper.converter.anthy

import dev.m1sk9.lunaticChat.paper.TestUtils
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Covers the dictionary that ships inside the jar.
 *
 * The size is asserted rather than "is not empty" because the point of the test is that the
 * packaged resource is the real dictionary: a truncated or substituted resource would otherwise
 * pass here and only fail later, when anthy refuses to read it.
 */
class AnthyDictionaryTest {
    @TempDir
    lateinit var directory: Path

    private val expectedSize = 22_897_008L

    @Test
    fun `extracts the bundled dictionary when the file is missing`() {
        val target = directory.resolve("nested/anthy.dic")

        val result = AnthyDictionary.ensurePresent(target, TestUtils.TestLogger())

        assertEquals(target, result, "returns the resolved path so callers can pass it on")
        assertTrue(Files.isRegularFile(target))
        assertEquals(expectedSize, Files.size(target))
    }

    @Test
    fun `the extracted file is byte for byte the bundled resource`() {
        val target = directory.resolve("anthy.dic")
        AnthyDictionary.ensurePresent(target, TestUtils.TestLogger())

        val extracted = Files.readAllBytes(target)
        val bundled = AnthyDictionary.bundled()!!.use { it.readAllBytes() }

        assertContentEquals(bundled, extracted)
    }

    @Test
    fun `leaves an existing dictionary untouched`() {
        val target = directory.resolve("anthy.dic")
        Files.write(target, "my own dictionary".toByteArray())

        AnthyDictionary.ensurePresent(target, TestUtils.TestLogger())

        assertEquals("my own dictionary", Files.readString(target), "an upgrade must not replace it")
    }

    @Test
    fun `does not leave the temporary copy behind`() {
        val target = directory.resolve("anthy.dic")

        AnthyDictionary.ensurePresent(target, TestUtils.TestLogger())

        val leftovers =
            Files.list(directory).use { paths ->
                paths.map { it.fileName.toString() }.filter { it.endsWith(".part") }.toList()
            }
        assertEquals(emptyList(), leftovers)
    }
}
