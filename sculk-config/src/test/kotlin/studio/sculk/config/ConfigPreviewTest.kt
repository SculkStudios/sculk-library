@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class CrateIcon(val material: String = "paper", @Range(min = 1, max = 99) val amount: Int = 1, val note: String? = null)

@Serializable
data class Crate(@NotBlank val name: String = "crate", val weight: Int = 10, val icon: CrateIcon? = null)

@Serializable
data class CrateTier(@SerialName("internal.name") @NotBlank val name: String = "", val votes: Int = 5)

@Serializable
enum class CrateSite { PUBLIC, PRIVATE }

@Serializable
data class CrateFile(
    val title: String = "Shop",
    val icon: CrateIcon = CrateIcon(),
    val broadcast: List<String> = emptyList(),
    val sites: Map<Int, String> = emptyMap(),
    val named: Map<String, String> = emptyMap(),
    val places: Map<CrateSite, String> = emptyMap(),
    val crates: List<Crate> = emptyList(),
    val tiers: List<CrateTier> = emptyList(),
    val groups: List<List<String>> = emptyList(),
)

/** What an editor with a filter may save and say, decided by the file as it is at the save. */
class ConfigPreviewTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("crates.yml")

    private val everything: (ConfigField) -> Boolean = { true }

    private fun without(vararg ends: String): (ConfigField) -> Boolean = { field -> ends.none { field.path.endsWith(it) } }

    private fun crates(text: String, options: ConfigOptions<CrateFile>.() -> Unit = {}): ConfigFile<CrateFile> {
        file.writeText(text.trimIndent() + "\n")
        return SculkConfig.load<CrateFile>(file) {
            environment = mapOf("COUNT" to "7", "TITLE" to "Market")::get
            options()
        }.getOrThrow()
    }

    private fun ConfigFile<CrateFile>.save(editable: (ConfigField) -> Boolean, vararg edits: ConfigEdit) = update(edits.toList(), editable)

    private fun assertRefused(result: SculkResult<*>, verb: String, about: String = "keeps out") {
        val refusal = assertInstanceOf(ProtectedSetting::class.java, result)
        assertTrue("would $verb " in refusal.message && about in refusal.message, refusal.message)
    }

    private fun icon(at: String, value: CrateIcon) = ConfigEdit.Replace(at, CrateIcon.serializer(), value)

    @Test
    fun `a replacement is judged by the file at the save and not by the one it was made from`() {
        val config = crates("icon: {material: paper, amount: 1}")
        val draft = icon("icon", CrateIcon("emerald", 1))
        assertNull(config.preview(listOf(draft), without(".amount")).refusal)
        config.update(mapOf("icon.amount" to "9")).getOrThrow()

        assertRefused(config.save(without(".amount"), draft), "change")
        assertEquals(CrateIcon("paper", 9), config.value.icon)
    }

    @Test
    fun `a replacement that keeps every setting kept out is saved`() {
        val config = crates("icon: {material: paper, amount: 4}")
        config.save(without(".amount"), icon("icon", CrateIcon("emerald", 4))).getOrThrow()
        assertEquals(CrateIcon("emerald", 4), config.value.icon)
    }

    @Test
    fun `an empty setting kept out is not the text null, either way round`() {
        val empty = crates("icon: {material: paper}")
        assertRefused(empty.save(without(".note"), icon("icon", CrateIcon("emerald", note = "null"))), "change")
        val text = crates("icon: {material: paper, note: 'null'}")
        assertRefused(text.save(without(".note"), icon("icon", CrateIcon("emerald", note = null))), "change")
    }

    @Test
    fun `an added entry nothing of which is shown is refused`() {
        val config = crates("broadcast: [public]")
        assertRefused(config.save(without("broadcast[1]"), ConfigEdit.Insert("broadcast[1]", "private")), "add")
        assertRefused(config.save(without("named.blocked"), ConfigEdit.Insert("named.blocked")), "add")
        assertRefused(config.save({ false }, ConfigEdit.Insert("groups[0]")), "add")
        config.save(without("broadcast[1]"), ConfigEdit.Insert("named.open", "yes")).getOrThrow()
    }

    @Test
    fun `an added entry takes the defaults of what is kept out and no other value`() {
        val config = crates("crates: []")
        val filter = without(".weight", ".amount")
        config.save(filter, ConfigEdit.Insert("crates[0]"), ConfigEdit.Set("crates[0].name", "first")).getOrThrow()
        val heavy = ConfigEdit.Replace("crates[1]", Crate.serializer(), Crate("second", weight = 99))
        assertRefused(config.save(filter, ConfigEdit.Insert("crates[1]"), heavy), "change")
        val stacked = ConfigEdit.Replace("crates[1]", Crate.serializer(), Crate("second", icon = CrateIcon("clock", 12)))
        assertRefused(config.save(filter, ConfigEdit.Insert("crates[1]"), stacked), "change")
        val single = ConfigEdit.Replace("crates[1]", Crate.serializer(), Crate("second", icon = CrateIcon("clock")))
        config.save(filter, ConfigEdit.Insert("crates[1]"), single).getOrThrow()
        assertEquals(listOf(Crate("first"), Crate("second", icon = CrateIcon("clock"))), config.value.crates)
    }

    @Test
    fun `nothing that holds a setting kept out is deleted or cleared`() {
        val config = crates("crates: [{name: a, weight: 3, icon: {material: paper, amount: 9}}, {name: b}]")
        assertRefused(config.save(without(".amount"), ConfigEdit.Clear("crates[0].icon")), "delete")
        assertRefused(config.save(without(".weight"), ConfigEdit.Remove("crates[1]")), "delete")
        config.save(without(".amount"), ConfigEdit.Remove("crates[1]")).getOrThrow()

        val preview = config.preview(emptyList(), without(".amount"))
        assertTrue(preview.keeps("crates[0].icon") && preview.keeps("crates[0]"))
        assertFalse(preview.keeps("crates[0].weight"))
    }

    @Test
    fun `a copy made in the draft may be deleted again, and the original with it may not`() {
        val config = crates("crates: [{name: a, weight: 3}]")
        val copied = config.preview(listOf(ConfigEdit.Copy("crates[0]", "crates[1]")), without(".weight"))
        assertNull(copied.refusal)
        assertFalse(copied.keeps("crates[0]") || copied.keeps("crates[1]"))
        assertTrue(copied.keeps("crates"))
    }

    @Test
    fun `an entry travels with what it keeps out to a place the filter answers alike`() {
        val config = crates("crates: [{name: a, weight: 3}, {name: b, weight: 4}]\nnamed: {open: x}")
        config.save(without(".weight"), ConfigEdit.Move("crates[0]", 1)).getOrThrow()
        assertEquals(listOf(4, 3), config.value.crates.map { it.weight })
        assertRefused(config.save(without("named.closed"), ConfigEdit.Rename("named.open", "closed")), "move")
        assertRefused(config.save(without("crates[1].weight"), ConfigEdit.Move("crates[0]", 1)), "move")
    }

    @Test
    fun `a whole-number key is judged by the key its text is read as`() {
        val config = crates("sites: {2: public}")
        assertRefused(config.save(without("sites.1"), ConfigEdit.Rename("sites.2", "01")), "move")
        assertRefused(config.save(without("sites.1"), ConfigEdit.Copy("sites.2", "sites.01")), "move")
        assertEquals(mapOf(2 to "public"), config.value.sites)
    }

    @Test
    fun `a setting that reads the environment since the question was asked is not written over`() {
        val config = crates("title: Shop")
        val answer = ConfigEdit.Set("title", "Outlet")
        assertNull(config.preview(listOf(answer), everything).refusal)
        file.writeText("title: \${TITLE}\n")
        config.reload().getOrThrow()

        assertRefused(config.save(everything, answer), "change", "read from the environment")
        assertTrue(file.readText().startsWith("title: \${TITLE}\n"), file.readText())
    }

    @Test
    fun `a replacement keeps a placeholder whose value it repeats and may not change it`() {
        val config = crates("icon:\n  material: paper\n  amount: \${COUNT}")
        for (filter in listOf(everything, without(".amount"))) {
            assertInstanceOf(ProtectedSetting::class.java, config.save(filter, icon("icon", CrateIcon("emerald", 2))))
        }
        config.save(without(".amount"), icon("icon", CrateIcon("emerald", 7))).getOrThrow()
        assertTrue("amount: \${COUNT}" in file.readText(), file.readText())
        assertTrue(config.preview(listOf(icon("icon", CrateIcon("clock", 7))), everything).fields.getValue("icon.amount").fromEnvironment)
    }

    @Test
    fun `a change that keeps a value and loses its placeholder is refused`() {
        val config = crates("sites:\n  2: \${TITLE}")
        // The save writes the key as 4, so the file's own line for 04 would be taken for another entry.
        assertRefused(config.save(everything, ConfigEdit.Rename("sites.2", "04")), "change", "read from the environment")
        config.save(everything, ConfigEdit.Rename("sites.2", "4")).getOrThrow()
        assertTrue("'4': \${TITLE}" in file.readText(), file.readText())
    }

    @Test
    fun `the saved settings an editor hands on leave out what it keeps out`() {
        val config = crates("broadcast: [A, internal, B]")
        val preview = config.preview(listOf(ConfigEdit.Move("broadcast[0]", 2))) { it.current != "internal" }
        assertEquals(setOf("broadcast[1]", "broadcast[2]"), preview.fields.keys.filterTo(HashSet()) { it.startsWith("broadcast") })
        assertNull(preview.saved["broadcast[1]"])
        assertEquals("B", preview.saved["broadcast[2]"]?.current)
    }

    @Test
    fun `a plugin's rule is withheld wherever it points while something is kept out`() {
        for (at in listOf("crates[0]", "crates[0].name", "")) {
            val config = crates("crates: [{name: a, weight: 10}]") {
                validate { ensure(it.crates.size <= 1, at, "at most one crate") { it.crates.first().weight } }
            }
            val add = listOf(ConfigEdit.Insert("crates[1]"))
            val withheld = assertInstanceOf(WithheldFailure::class.java, config.preview(add, without(".weight")).problem)
            assertFalse("10" in withheld.message || "at most" in withheld.message, withheld.message)
            assertInstanceOf(WithheldFailure::class.java, config.update(add, without(".weight")))
            assertInstanceOf(InvalidConfig::class.java, config.preview(add, everything).problem)
        }
    }

    @Test
    fun `the decoder's words are told only about a setting that is shown`() {
        val config = crates("crates: [{name: a}]")
        val blank = listOf(ConfigEdit.Set("crates[0].name", ""))
        assertInstanceOf(InvalidConfig::class.java, config.preview(blank, without(".weight")).problem)
        assertInstanceOf(WithheldFailure::class.java, config.preview(blank, without("[0].name")).problem)
    }

    @Test
    fun `a problem names a quoted key as the settings do, so a kept out one is recognised`() {
        val config = crates("tiers: []")
        val add = listOf(ConfigEdit.Insert("tiers[0]"))
        val problem = assertInstanceOf(InvalidConfig::class.java, config.preview(add, everything).problem)
        assertEquals("tiers[0].\"internal.name\"", problem.path)
        assertInstanceOf(WithheldFailure::class.java, config.preview(add, without("\"internal.name\"")).problem)
    }

    @Test
    fun `an empty list or map is shown when a setting it could hold would be`() {
        val config = crates("title: Shop")
        fun shows(path: String, editable: (ConfigField) -> Boolean) = config.preview(emptyList(), editable).shows(path)
        assertTrue(shows("places") { it.path == "places.private" })
        assertTrue(shows("groups") { it.path == "groups[0][0]" })
        assertFalse(shows("groups") { false })
        assertFalse(shows("") { false })
        assertFalse(shows("crates") { it.path == "title" })
    }

    @Test
    fun `a draft that no longer applies shows the file and says why`() {
        val config = crates("crates: [{name: a}]")
        val preview = config.preview(listOf(ConfigEdit.Remove("crates[3]")), everything)
        assertInstanceOf(InvalidConfig::class.java, preview.stale)
        assertEquals("a", preview.fields.getValue("crates[0].name").current)
        assertInstanceOf(SculkFailure::class.java, config.update(listOf(ConfigEdit.Remove("crates[3]")), everything))
    }
}
