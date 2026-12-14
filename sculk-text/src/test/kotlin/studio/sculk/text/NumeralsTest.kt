@file:OptIn(SculkExperimental::class)

package studio.sculk.text

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

class NumeralsTest {
    @Test
    fun `Roman numerals write every number from 1 to 3999 and read each one back`() {
        assertEquals("I", 1.toRoman())
        assertEquals("IV", 4.toRoman())
        assertEquals("XIV", 14.toRoman())
        assertEquals("MCMXCIV", 1994.toRoman())
        assertEquals("MMMCMXCIX", 3999.toRoman())
        for (number in 1..RomanNumerals.MAX) {
            assertEquals(number, RomanNumerals.parse(number.toRoman()).getOrThrow())
        }
        assertEquals(14, RomanNumerals.parse(" xiv ").getOrThrow())
    }

    @Test
    fun `numbers outside 1 to 3999 are a programming error and non-standard numerals are invalid input`() {
        assertThrows<IllegalArgumentException> { 0.toRoman() }
        assertThrows<IllegalArgumentException> { 4000.toRoman() }
        listOf("IIII", "IC", "VV", "MMMM", "", "XIVQ", "12").forEach {
            assertTrue(RomanNumerals.parse(it) is SculkFailure.InvalidInput, it)
        }
    }

    @Test
    fun `English ordinals take st, nd and rd except in the teens`() {
        val expected = mapOf(
            1L to "1st", 2L to "2nd", 3L to "3rd", 4L to "4th", 11L to "11th", 12L to "12th", 13L to "13th",
            21L to "21st", 22L to "22nd", 23L to "23rd", 101L to "101st", 111L to "111th", 0L to "0th", -2L to "-2nd",
        )
        expected.forEach { (number, ordinal) -> assertEquals(ordinal, number.toOrdinal()) }
        assertEquals("3rd", 3.toOrdinal())
    }

    @Test
    fun `ordinals render through translations by the locale's ordinal rules`() {
        val translations = Translations.of(
            Locale.ENGLISH,
            mapOf(
                Locale.ENGLISH to
                    mapOf("place.one" to "<count>st place", "place.two" to "<count>nd place", "place.other" to "<count>th place"),
                Locale.of("nl") to mapOf("ordinal.other" to "<count>e", "place.other" to "<count>e plaats"),
            ),
        )
        val plain = PlainTextComponentSerializer.plainText()
        assertEquals("1e", plain.serialize(Ordinals.render(1, translations, Locale.of("nl"))))
        assertEquals("22nd", plain.serialize(Ordinals.render(22, translations, Locale.ENGLISH)))
        assertEquals("21st place", plain.serialize(translations.ordinal("place", 21, Locale.ENGLISH)))
        assertEquals("13th place", plain.serialize(translations.ordinal("place", 13, Locale.ENGLISH)))
        assertEquals("3e plaats", plain.serialize(translations.ordinal("place", 3, Locale.of("nl"))))
    }

    @Test
    fun `every CLDR integer sample of every locale's ordinal rules is in its category`() {
        val ordinals = Path.of(checkNotNull(System.getProperty("sculk.cldr.ordinals")) { "The build passes the CLDR file." })
        val text = Files.readString(ordinals).substringAfter("\"plurals-type-ordinal\"")
        val block = Regex(""""([A-Za-z-]+)":\s*\{([^}]*)}""")
        val rule = Regex(""""pluralRule-count-(\w+)":\s*"([^"]*)"""")
        val mismatches = mutableListOf<String>()
        var checked = 0
        block.findAll(text).forEach { locale ->
            rule.findAll(locale.groupValues[2]).forEach { match ->
                val category = PluralCategory.valueOf(match.groupValues[1].uppercase())
                match.groupValues[2].substringAfter("@integer", "").substringBefore("@decimal").split(',').map(String::trim)
                    .filter { it.isNotEmpty() && it.none { c -> c == 'c' || c == 'e' || c == '…' } }
                    .flatMap { item -> item.split('~').map(String::toLong).let { (it.first()..it.last()).toList() } }
                    .forEach { count ->
                        checked++
                        val actual = PluralCategory.ordinal(count, Locale.forLanguageTag(locale.groupValues[1]))
                        if (actual != category) mismatches += "${locale.groupValues[1]} $count: expected $category, got $actual"
                    }
            }
        }
        assertTrue(checked > 1_000, "only $checked samples were read")
        assertEquals(emptyList<String>(), mismatches.take(20), "${mismatches.size} of $checked samples disagree")
    }
}
