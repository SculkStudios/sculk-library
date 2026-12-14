@file:OptIn(SculkExperimental::class)

package studio.sculk.text

import net.kyori.adventure.text.Component
import studio.sculk.annotation.SculkExperimental
import java.util.Locale

/** Ordinal numbers, `1st`, `2nd`, `3rd`, `11th`, in English or in any language a [Translations] covers. */
@SculkExperimental
public object Ordinals {
    /** The key prefix [render] reads by default: `ordinal.one`. */
    public const val DEFAULT_KEYS: String = "ordinal"

    /** [number] as an English ordinal: `1st`, `22nd`, `103rd`, `111th`, `-2nd`. */
    public fun english(number: Long): String = number.toString() + when (PluralCategory.ordinal(number, Locale.ENGLISH)) {
        PluralCategory.ONE -> "st"
        PluralCategory.TWO -> "nd"
        PluralCategory.FEW -> "rd"
        else -> "th"
    }

    /**
     * [number] as an ordinal in [locale] from [translations]: the form of `<keys>` its
     * [PluralCategory.ordinal] names, such as `ordinal.one=<count>st` and `ordinal.other=<count>th` in
     * English or just `ordinal.other=<count>e` in Dutch, with `<count>` the number. Falls back to
     * [english] when the translations have no form of [keys].
     */
    public fun render(number: Long, translations: Translations, locale: Locale, keys: String = DEFAULT_KEYS): Component =
        translations.pluralForm(keys, number, locale, PluralCategory::ordinal)
            ?.let { translations.text.render(it.template, "count" to number) }
            ?: Component.text(english(number))
}

/** This number as an English ordinal: `1.toOrdinal()` is `1st`. */
@SculkExperimental
public fun Int.toOrdinal(): String = Ordinals.english(toLong())

/** This number as an English ordinal: `22L.toOrdinal()` is `22nd`. */
@SculkExperimental
public fun Long.toOrdinal(): String = Ordinals.english(this)
