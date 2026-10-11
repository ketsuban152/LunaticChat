package dev.m1sk9.lunaticChat.paper.converter

/**
 * Turns hiragana into Japanese (kanji/kana).
 *
 * This is the second stage of the romaji conversion pipeline, separated from the romaji and
 * hiragana stages that [KanaConverter] handles. `RomanjiConverter` talks to this interface
 * rather than to a concrete client so the pipeline can run either through the Google IME API
 * ([GoogleIMEClient]) or entirely in-process on the anthy WebAssembly engine
 * (`dev.m1sk9.lunaticChat.paper.converter.anthy.AnthyWasmConverter`).
 *
 * Implementations are called concurrently: `RomanjiConverter` converts the words of one
 * message in parallel, so an implementation must tolerate overlapping calls.
 */
interface KanjiConverter {
    /**
     * Converts the given hiragana.
     *
     * Failures are reported by throwing, because the caller's degradation differs per cause
     * (a timeout must not be cached as "this word has no conversion", any other failure may
     * fall back to the hiragana itself).
     *
     * @param input Hiragana (or mixed kana) text.
     * @return The converted text.
     */
    suspend fun convert(input: String): String
}
