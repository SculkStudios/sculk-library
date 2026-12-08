package studio.sculk.tooling.text

import studio.sculk.annotation.SculkInternal
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.name

/** One translation problem: the [file] and [key] it is in, what is wrong and how to fix it. */
@SculkInternal
public data class TranslationFinding(val file: String, val key: String, val problem: String, val fix: String, val error: Boolean) {
    override fun toString(): String = "${if (error) "error" else "warning"}: $file: $key: $problem $fix"
}

/** One `messages[_language[_COUNTRY]].properties` file: its name, its locale tag (null for `messages.properties`) and its entries. */
@SculkInternal
public data class TranslationBundle(val file: String, val locale: String?, val entries: Map<String, String>)

/**
 * Lints a plugin's translation bundles in the layout `sculk-text`'s `Translations` loads: every locale against the
 * default locale's bundle (`messages_<default>.properties` together with `messages.properties`). A key with plural
 * forms (`coins.one`, `coins.other`) counts as one key. Missing keys and placeholder mismatches are errors; keys
 * the default bundle lacks are warnings, because `Translations` never looks them up.
 */
@SculkInternal
public object TranslationLint {
    private val FILE = Regex("""messages(?:_([a-z]{2,3})(?:_([A-Z]{2}))?)?\.properties""")
    private val PLURAL_SUFFIXES = listOf("zero", "one", "two", "few", "many", "other")

    // A tag opens with a name in TagNames' alphabet; `\<` is MiniMessage's escape, and closing tags carry no value.
    private val TAG = Regex("""(?<!\\)<([a-z0-9_-]+)((?::[^>]*)?)>""")

    /**
     * MiniMessage's standard tags and their aliases, Sculk's glyph tags and the styles of `Theme.DEFAULT`; none of them
     * is a value the plugin passes, so a translation may use them freely.
     */
    public val BUILT_IN_TAGS: Set<String> = setOf(
        "black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple", "gold", "gray", "grey", "dark_gray",
        "dark_grey", "blue", "green", "aqua", "red", "light_purple", "yellow", "white", "color", "colour", "c",
        "bold", "b", "italic", "i", "em", "underlined", "u", "strikethrough", "st", "obfuscated", "obf", "reset",
        "click", "hover", "key", "lang", "tr", "translate", "lang_or", "tr_or", "translate_or", "insert", "insertion",
        "rainbow", "gradient", "transition", "font", "newline", "br", "selector", "sel", "score", "nbt", "data", "pride",
        "shadow", "sprite", "head", "glyph", "shift",
        "primary", "secondary", "value", "muted", "success", "warning", "danger",
    )

    /** Reads every bundle file in [directory] as UTF-8, in name order. Files with other names are ignored. */
    public fun read(directory: Path): List<TranslationBundle> {
        if (!Files.isDirectory(directory)) return emptyList()
        return Files.list(directory).use { listing -> listing.toList() }.sortedBy { it.name }.mapNotNull { file ->
            val (language, country) = FILE.matchEntire(file.name)?.destructured ?: return@mapNotNull null
            val locale = when {
                language.isEmpty() -> null
                country.isEmpty() -> language
                else -> "${language}_$country"
            }
            val properties = Properties().apply { Files.newBufferedReader(file, Charsets.UTF_8).use(::load) }
            TranslationBundle(file.name, locale, properties.stringPropertyNames().associateWith(properties::getProperty))
        }
    }

    /**
     * Every finding in [bundles], with [defaultLocale] (`en`, `en_US`) as the reference. Tags named in [styles] are
     * the plugin's own theme styles, which a translation may use where the default does not.
     */
    public fun lint(bundles: List<TranslationBundle>, defaultLocale: String, styles: Set<String> = emptySet()): List<TranslationFinding> {
        val defaults = bundles.filter { it.locale == null || it.locale == defaultLocale }
        if (defaults.isEmpty()) {
            return listOf(
                TranslationFinding(
                    "messages_$defaultLocale.properties",
                    "*",
                    "The default locale $defaultLocale has no bundle, so there is nothing to check the translations against.",
                    "Add messages_$defaultLocale.properties or messages.properties, or set the default locale to one that exists.",
                    error = true,
                ),
            )
        }
        val reference = defaults.fold(emptyMap<String, String>()) { merged, bundle -> merged + bundle.entries }
        val ignored = BUILT_IN_TAGS + styles
        val plurals = reference.keys.mapNotNull(::pluralStem).filter { "$it.other" in reference }.toSet()
        val referenceKeys = group(reference, plurals)
        val byLocale = bundles.filter { it !in defaults }
        return byLocale.flatMap { bundle ->
            val locale = bundle.locale ?: return@flatMap emptyList()
            // A regional bundle falls back to its language's bundle, so only what neither has is missing.
            val language = byLocale.firstOrNull { it.locale == locale.substringBefore('_') && it !== bundle }
            val inherited = if (language != null && '_' in locale) group(language.entries, plurals).keys else emptySet()
            lintBundle(bundle, referenceKeys, inherited, plurals, ignored, defaultLocale)
        }
    }

    private fun lintBundle(
        bundle: TranslationBundle,
        reference: Map<String, List<String>>,
        inherited: Set<String>,
        plurals: Set<String>,
        ignored: Set<String>,
        defaultLocale: String,
    ): List<TranslationFinding> = buildList {
        val translated = group(bundle.entries, plurals)
        (reference.keys - translated.keys - inherited).sorted().forEach { key ->
            add(
                TranslationFinding(
                    bundle.file,
                    key,
                    "is missing, so players with this locale see the $defaultLocale text.",
                    "Translate it, or copy the $defaultLocale entry until it is translated.",
                    error = true,
                ),
            )
        }
        (translated.keys - reference.keys).sorted().forEach { key ->
            add(
                TranslationFinding(
                    bundle.file,
                    key,
                    "is not in the $defaultLocale bundle, so it is never looked up.",
                    "Remove it, rename it to the key the $defaultLocale bundle uses, or add it there too.",
                    error = false,
                ),
            )
        }
        for ((key, values) in translated) {
            val expected = reference[key] ?: continue
            if (key in plurals && "$key.other" !in bundle.entries) {
                add(
                    TranslationFinding(
                        bundle.file,
                        "$key.other",
                        "is missing; every plural needs an other form to fall back to.",
                        "Add $key.other.",
                        error = true,
                    ),
                )
            }
            val wanted = expected.flatMapTo(sortedSetOf()) { placeholders(it, ignored) }
            val found = values.flatMapTo(sortedSetOf()) { placeholders(it, ignored) }
            // A plural form may leave its count out, as in "one coin".
            val missing = wanted - found - (if (key in plurals) setOf("count") else emptySet())
            val unknown = found - wanted
            if (missing.isNotEmpty()) {
                val consequence = if (missing.size == 1) "that value never shows" else "those values never show"
                add(
                    TranslationFinding(
                        bundle.file,
                        key,
                        "leaves out ${tags(missing)}, so $consequence.",
                        "Use the same placeholders as the $defaultLocale text.",
                        error = true,
                    ),
                )
            }
            if (unknown.isNotEmpty()) {
                add(
                    TranslationFinding(
                        bundle.file,
                        key,
                        "uses ${tags(unknown)}, which the $defaultLocale text does not, so nothing fills it.",
                        "Use only the $defaultLocale text's placeholders, or name your theme styles with translations { style() }.",
                        error = true,
                    ),
                )
            }
        }
    }

    /** The placeholders in [template]: tag names outside [ignored], with the index of positional `<arg:N>` tags. */
    internal fun placeholders(template: String, ignored: Set<String>): Set<String> = TAG.findAll(template).mapNotNull { match ->
        val (name, arguments) = match.destructured
        when {
            name == "arg" || name == "argument" -> "arg" + arguments.split(':').take(2).joinToString(":")
            name in ignored -> null
            else -> name
        }
    }.toSet()

    /** Keys with their templates, every plural form of a stem in [plurals] gathered under the stem. */
    private fun group(entries: Map<String, String>, plurals: Set<String>): Map<String, List<String>> =
        entries.entries.groupBy({ (key, _) -> pluralStem(key)?.takeIf { it in plurals } ?: key }, { it.value })

    private fun pluralStem(key: String): String? = PLURAL_SUFFIXES.firstOrNull { key.endsWith(".$it") }?.let { key.removeSuffix(".$it") }

    private fun tags(names: Set<String>): String = names.joinToString(", ") { "<$it>" }
}
