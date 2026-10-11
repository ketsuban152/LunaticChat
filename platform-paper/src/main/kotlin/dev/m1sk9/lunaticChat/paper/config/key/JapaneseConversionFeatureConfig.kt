package dev.m1sk9.lunaticChat.paper.config.key

import dev.m1sk9.lunaticChat.paper.config.LenientBoolean
import kotlinx.serialization.Serializable

/**
 * @property enabled Whether romaji-to-Japanese conversion is offered to players
 * @property engine Which kanji converter to use: `google` (the Google IME API) or `anthy`
 *   (the bundled WebAssembly engine). An unknown value logs a warning and falls back to
 *   `google`, so a typo cannot silently disable conversion.
 * @property cache Conversion cache tuning
 * @property api Google IME request tuning
 * @property anthy anthy engine tuning (only read when [engine] is `anthy`)
 */
@Serializable
data class JapaneseConversionFeatureConfig(
    val enabled: LenientBoolean = false,
    val engine: String = "google",
    val cache: ConversionCacheConfig = ConversionCacheConfig(),
    val api: ConversionApiConfig = ConversionApiConfig(),
    val anthy: AnthyConversionConfig = AnthyConversionConfig(),
)

/**
 * @property maxEntries Upper bound on cached word conversions
 * @property saveIntervalSeconds How often the cache is flushed to disk
 * @property filePath Cache file, relative to the plugin data folder
 */
@Serializable
data class ConversionCacheConfig(
    val maxEntries: Int = 500,
    val saveIntervalSeconds: Int = 300,
    val filePath: String = "conversion_cache.json",
)

/**
 * anthy engine settings.
 *
 * @property dictionary `anthy.dic`, relative to the plugin data folder (an absolute path is
 *   accepted too). The file is ~23 MB and is not shipped with the plugin.
 * @property workDirectory Writable directory, relative to the plugin data folder, for anthy's
 *   private dictionary and history files.
 * @property sentenceLevel Convert a whole message in one call. anthy is a sentence engine, so
 *   this is on by default; turning it off restores the word-by-word behaviour of the API
 *   engine.
 */
@Serializable
data class AnthyConversionConfig(
    val dictionary: String = "anthy.dic",
    val workDirectory: String = "anthy-work",
    val sentenceLevel: Boolean = true,
)

/**
 * @property timeout Per-request timeout in milliseconds
 */
@Serializable
data class ConversionApiConfig(
    val timeout: Long = 3000,
)
