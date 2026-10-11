package dev.m1sk9.lunaticChat.paper.converter.anthy

import com.dylibso.chicory.runtime.ExportFunction
import com.dylibso.chicory.runtime.ImportValues
import com.dylibso.chicory.runtime.Instance
import com.dylibso.chicory.runtime.Memory
import com.dylibso.chicory.wasi.WasiOptions
import com.dylibso.chicory.wasi.WasiPreview1
import com.dylibso.chicory.wasm.Parser
import dev.m1sk9.lunaticChat.engine.debug.DebugCategory
import dev.m1sk9.lunaticChat.engine.debug.DebugLogger
import dev.m1sk9.lunaticChat.paper.StoppableService
import dev.m1sk9.lunaticChat.paper.converter.KanjiConverter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.locks.ReentrantLock
import java.util.logging.Logger
import kotlin.concurrent.withLock

/**
 * anthy-9100 running as a WebAssembly module inside the server's JVM, through Chicory.
 *
 * The alternative is the Google IME API: a network round trip per message, an external
 * dependency, and the only stage of the pipeline that leaves the process. This engine keeps
 * conversion local, at the cost of a ~23 MB dictionary file and ~25 MB of heap.
 *
 * What it does is deliberately small: hand it hiragana, get Japanese back. anthy is a
 * sentence-level engine (it segments and reorders), so it is fed whole messages rather than
 * single words - see `RomanjiConverter`'s `sentenceLevel`.
 *
 * **Concurrency.** A module instance carries anthy's context, so overlapping calls would
 * corrupt it: every use is serialized on [lock]. One instance therefore also means one
 * dictionary copy in linear memory, which is why there is exactly one.
 *
 * **Threading.** The conversion is CPU-bound JVM bytecode (~30 ms per message, measured), so
 * it runs on [Dispatchers.IO] and blocks that thread only for the conversion itself.
 *
 * @property dictionary the `anthy.dic` this instance reads.
 */
class AnthyWasmConverter internal constructor(
    private val wasi: WasiPreview1,
    private val instance: Instance,
    private val logger: Logger,
    private val debug: DebugLogger,
    private val dictionary: Path,
) : KanjiConverter,
    StoppableService {
    private val alloc: ExportFunction = instance.export("lcanthy_alloc")
    private val free: ExportFunction = instance.export("lcanthy_free")
    private val setDic: ExportFunction = instance.export("lcanthy_set_dic")
    private val setHome: ExportFunction = instance.export("lcanthy_set_home")
    private val init: ExportFunction = instance.export("lcanthy_init")
    private val convertFn: ExportFunction = instance.export("lcanthy_convert")

    private val memory: Memory get() = instance.memory()
    private val lock = ReentrantLock()

    /**
     * Converts one message's worth of hiragana.
     *
     * A negative result means anthy refused the input (which happens for anything that is not
     * kana, and for inputs it cannot segment). The hiragana is returned unchanged then, the
     * same way the pipeline degrades when the API fails, rather than throwing: the caller has
     * already decided this text is convertible, and an unsegmentable message should still be
     * delivered.
     */
    override suspend fun convert(input: String): String =
        withContext(Dispatchers.IO) {
            val bytes = input.toByteArray(StandardCharsets.UTF_8)

            lock.withLock {
                // anthy wants NUL-terminated strings; the +1 leaves room for it.
                val inPtr = alloc.apply((bytes.size + 1).toLong())[0]
                val outCap = maxOf(256L, bytes.size * 4L + 16L)
                val outPtr = alloc.apply(outCap)[0]

                try {
                    memory.write(inPtr.toInt(), bytes)

                    val written = convertFn.apply(inPtr, bytes.size.toLong(), outPtr, outCap)[0].toInt()
                    if (written < 0) {
                        debug.log(DebugCategory.CONVERSION) { "anthy refused '$input' ($written)" }
                        return@withLock input
                    }
                    String(memory.readBytes(outPtr.toInt(), written), StandardCharsets.UTF_8)
                } finally {
                    free.apply(inPtr)
                    free.apply(outPtr)
                }
            }
        }

    /** Releases the module (and with it the dictionary it mapped). Called once, on shutdown. */
    override fun stop() {
        lock.withLock {
            runCatching { wasi.close() }
                .onFailure { logger.warning("Failed to close the anthy engine: ${it.message}") }
        }
    }

    private fun start() {
        // libc's constructors. Without this the module has no environment, no allocator state
        // and no stdio, and every lcanthy_* call traps.
        instance.export("_initialize").apply()

        val dictionaryInWasi = "$DICTIONARY_PREOPEN/${dictionary.fileName}"
        val rc =
            lock.withLock {
                withStagedString(dictionaryInWasi) { ptr, len -> setDic.apply(ptr, len) }
                withStagedString(WORK_PREOPEN) { ptr, len -> setHome.apply(ptr, len) }
                init.apply()[0].toInt()
            }

        check(rc == 0) { "anthy_init failed with rc=$rc (dictionary: $dictionaryInWasi)" }

        logger.info("anthy engine ready: ${dictionary.fileName} (${Files.size(dictionary)} bytes)")
    }

    /** Allocates [value] in the module's memory, runs [body] with (ptr, byteLength), frees it. */
    private inline fun withStagedString(
        value: String,
        body: (ptr: Long, len: Long) -> Unit,
    ) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        val ptr = alloc.apply((bytes.size + 1).toLong())[0]
        try {
            memory.write(ptr.toInt(), bytes)
            body(ptr, bytes.size.toLong())
        } finally {
            free.apply(ptr)
        }
    }

    companion object {
        /**
         * The AOT machine's module structure, next to its own class in the jar. The function
         * bodies are JVM bytecode (generated ahead of time by the Chicory build-time
         * compiler); this is what is left of the module at runtime, and it is all the
         * generated machine needs.
         */
        private const val MODULE_RESOURCE = "/dev/m1sk9/lunaticChat/paper/converter/anthy/AnthyAot.meta"

        /** WASI preopens: the directory holding the dictionary, and anthy's writable directory. */
        private const val DICTIONARY_PREOPEN = "/dict"
        private const val WORK_PREOPEN = "/work"

        /**
         * Starts an engine on [dictionary].
         *
         * @param dictionary the `anthy.dic` to read (22.9 MB for the alt-cannadic build).
         * @param workDirectory writable directory for anthy's private dictionary and history.
         * @throws IllegalStateException if the dictionary is missing, the module cannot start,
         *   or the AOT machine is absent from the jar.
         */
        fun open(
            dictionary: Path,
            workDirectory: Path,
            logger: Logger,
            debug: DebugLogger = DebugLogger.Disabled,
        ): AnthyWasmConverter {
            check(Files.isRegularFile(dictionary)) {
                "anthy dictionary not found: $dictionary (see anthy/README.md)"
            }
            Files.createDirectories(workDirectory)

            val wasi =
                WasiPreview1
                    .builder()
                    .withOptions(
                        WasiOptions
                            .builder()
                            // WASI has no passwd database, so HOME is supplied explicitly.
                            .withEnvironment("HOME", WORK_PREOPEN)
                            .withDirectory(DICTIONARY_PREOPEN, dictionary.parent)
                            .withDirectory(WORK_PREOPEN, workDirectory)
                            .withStdout(System.out)
                            .withStderr(System.err)
                            .build(),
                    ).build()

            try {
                val module =
                    checkNotNull(AnthyWasmConverter::class.java.getResourceAsStream(MODULE_RESOURCE)) {
                        "missing $MODULE_RESOURCE in the plugin jar (run :platform-paper:anthyAot)"
                    }.use { Parser.parse(it) }

                val instance =
                    Instance
                        .builder(module)
                        // Kotlin needs the spread: addFunction is a vararg of ImportFunction and
                        // toHostFunctions() hands back an array of the HostFunction subtype.
                        .withImportValues(ImportValues.builder().addFunction(*wasi.toHostFunctions()).build())
                        .withMachineFactory { target -> AnthyAotMachine(target) }
                        .build()

                val converter = AnthyWasmConverter(wasi, instance, logger, debug, dictionary)
                converter.start()
                return converter
            } catch (e: Throwable) {
                runCatching { wasi.close() }
                throw e
            }
        }
    }
}
