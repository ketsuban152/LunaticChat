package dev.m1sk9.lunaticChat.paper.converter.anthy

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.logging.Logger
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Drives the real anthy engine through the WebAssembly module.
 *
 * This is the only test that proves the AOT machine, the module and the dictionary agree;
 * everything else about the engine is exercised with fakes.
 *
 * It runs against the dictionary that ships in the jar (extracted once into `build/`), so no
 * setup is needed. Set `ANTHY_DIC` to test against a different dictionary instead - another
 * build's, or one whose contents matter to the caller.
 */
class AnthyWasmConverterTest {
    @TempDir
    lateinit var workDirectory: Path

    private fun dictionary(): Path {
        val configured = System.getenv("ANTHY_DIC")
        if (configured != null) {
            val path = Path.of(configured)
            assumeTrue(Files.isRegularFile(path)) { "ANTHY_DIC does not exist: $path" }
            return path
        }
        // The dictionary ships in the jar. Extracting it once per build directory keeps the
        // three tests below from copying 23 MB each.
        return AnthyDictionary.ensurePresent(
            Path.of("build/anthy-test/anthy.dic"),
            Logger.getLogger("AnthyWasmConverterTest"),
        )
    }

    private fun <T> withEngine(body: (AnthyWasmConverter) -> T): T {
        val engine = AnthyWasmConverter.open(dictionary(), workDirectory, Logger.getLogger("AnthyWasmConverterTest"))
        return try {
            body(engine)
        } finally {
            engine.stop()
        }
    }

    @Test
    fun `converts sentences the way the native build does`() =
        withEngine { engine ->
            runBlocking {
                assertEquals("今日は世界", engine.convert("こんにちはせかい"))
                assertEquals("今日はいい天気ですね", engine.convert("きょうはいいてんきですね"))
                assertEquals("漢字変換", engine.convert("かんじへんかん"))
                assertEquals("日本語入力", engine.convert("にほんごにゅうりょく"))
            }
        }

    @Test
    fun `repeats the same answer when called again`() =
        withEngine { engine ->
            runBlocking {
                repeat(3) {
                    assertEquals("今日は世界", engine.convert("こんにちはせかい"))
                }
            }
        }

    @Test
    fun `serialises overlapping calls instead of corrupting the context`() =
        withEngine { engine ->
            runBlocking {
                val results =
                    (1..8)
                        .map { async(Dispatchers.Default) { engine.convert("かんじへんかん") } }
                        .map { it.await() }

                assertEquals(List(8) { "漢字変換" }, results)
            }
        }
}
