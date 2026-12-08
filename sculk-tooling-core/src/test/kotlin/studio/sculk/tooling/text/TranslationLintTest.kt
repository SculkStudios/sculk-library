package studio.sculk.tooling.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class TranslationLintTest {
    private val english = TranslationBundle(
        "messages_en.properties",
        "en",
        mapOf(
            "shop.welcome" to "<primary>Welcome, <player>!",
            "shop.bought" to "You bought <item> for <price>.",
            "coins.one" to "<count> coin",
            "coins.other" to "<count> coins",
            "slot" to "Slot <arg:0>",
        ),
    )

    private fun lint(vararg bundles: TranslationBundle, styles: Set<String> = emptySet()) =
        TranslationLint.lint(listOf(english, *bundles), "en", styles)

    @Test
    fun `a complete translation with its own styling and plural forms has no findings`() {
        val german = TranslationBundle(
            "messages_de.properties",
            "de",
            mapOf(
                "shop.welcome" to "<gold><b>Willkommen</b>, <player>!",
                "shop.bought" to "Du hast <item> für <price> gekauft.",
                "coins.one" to "eine Münze",
                "coins.other" to "<count> Münzen",
                "slot" to "Platz <arg:0>",
            ),
        )
        assertEquals(emptyList<TranslationFinding>(), lint(german))
    }

    @Test
    fun `a missing key is an error naming the file, the key and the fix`() {
        val dutch = TranslationBundle("messages_nl.properties", "nl", english.entries - "shop.bought")
        val finding = lint(dutch).single()
        assertEquals("messages_nl.properties", finding.file)
        assertEquals("shop.bought", finding.key)
        assertTrue(finding.error)
        assertTrue(finding.toString().contains("is missing"), finding.toString())
        assertTrue(finding.fix.contains("Translate it"))
    }

    @Test
    fun `plural forms count as one key, and a language may add forms the default lacks`() {
        val polish = TranslationBundle(
            "messages_pl.properties",
            "pl",
            english.entries - "coins.one" - "coins.other" + mapOf(
                "coins.one" to "<count> moneta",
                "coins.few" to "<count> monety",
                "coins.many" to "<count> monet",
                "coins.other" to "<count> monety",
            ),
        )
        assertEquals(emptyList<TranslationFinding>(), lint(polish))
    }

    @Test
    fun `a plural without its other form is an error`() {
        val french = TranslationBundle("messages_fr.properties", "fr", english.entries - "coins.other")
        val finding = lint(french).single()
        assertEquals("coins.other", finding.key)
        assertTrue(finding.error)
    }

    @Test
    fun `an extra key is a warning that it is never looked up`() {
        val spanish = TranslationBundle("messages_es.properties", "es", english.entries + ("shop.welcom" to "Hola"))
        val finding = lint(spanish).single()
        assertEquals("shop.welcom", finding.key)
        assertTrue(!finding.error && finding.problem.contains("never looked up"), finding.toString())
    }

    @Test
    fun `placeholders a translation drops or invents are errors, and declared styles are not placeholders`() {
        val italian = TranslationBundle(
            "messages_it.properties",
            "it",
            english.entries + mapOf("shop.bought" to "<brand>Hai comprato <item> per <cost>.", "slot" to "Slot <arg:1>"),
        )
        val findings = lint(italian, styles = setOf("brand"))
        assertEquals(4, findings.size, findings.toString())
        assertTrue(findings.any { it.key == "shop.bought" && it.problem.contains("leaves out <price>") }, findings.toString())
        assertTrue(findings.any { it.key == "shop.bought" && it.problem.contains("uses <cost>") }, findings.toString())
        assertTrue(findings.any { it.key == "slot" && it.problem.contains("<arg:0>") }, findings.toString())
    }

    @Test
    fun `a regional bundle inherits what its language bundle has`() {
        val portuguese = TranslationBundle("messages_pt.properties", "pt", english.entries)
        val brazilian = TranslationBundle("messages_pt_BR.properties", "pt_BR", mapOf("shop.welcome" to "Bem-vindo, <player>!"))
        assertEquals(emptyList<TranslationFinding>(), lint(portuguese, brazilian))
        assertEquals(listOf("coins", "shop.bought", "slot"), lint(brazilian).map { it.key })
    }

    @Test
    fun `escaped tags are text, not placeholders`() {
        assertEquals(setOf("player"), TranslationLint.placeholders("""\<item> for <player>""", TranslationLint.BUILT_IN_TAGS))
    }

    @Test
    fun `without a default bundle the lint says so instead of reporting every key`() {
        val finding = TranslationLint.lint(listOf(english), "de").single()
        assertTrue(finding.error && finding.problem.contains("has no bundle"), finding.toString())
    }

    @Test
    fun `bundles are read from properties files as UTF-8, and messages properties belongs to the default locale`(@TempDir dir: Path) {
        Files.writeString(dir.resolve("messages.properties"), "greeting=Hello\nfarewell=Bye\n")
        Files.writeString(dir.resolve("messages_de.properties"), "greeting=Grüß dich\n")
        Files.writeString(dir.resolve("config.yml"), "ignored: true\n")
        val bundles = TranslationLint.read(dir)
        assertEquals(listOf(null, "de"), bundles.map { it.locale })
        assertEquals("Grüß dich", bundles[1].entries["greeting"])
        assertEquals(listOf("farewell"), TranslationLint.lint(bundles, "en").map { it.key })
    }
}
