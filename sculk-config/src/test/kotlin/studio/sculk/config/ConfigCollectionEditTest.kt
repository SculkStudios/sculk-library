@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
enum class RewardKind { Command, Message, Item }

@Serializable
data class PrizeItem(
    @Comment("Minecraft item id.")
    val material: String = "paper",
    @Range(min = 1, max = 64)
    val amount: Int = 1,
    val lore: List<String> = emptyList(),
    val enchantments: Map<String, Int> = emptyMap(),
)

@Serializable
data class PrizeAction(
    @Comment("What the action does.")
    val type: RewardKind = RewardKind.Command,
    @Comment("The command, message or label.")
    val value: String = "",
    @Comment("Chance this action runs, from 0.0 to 1.0.")
    @DecimalRange(min = 0.0, max = 1.0)
    val chance: Double = 1.0,
    val permission: String? = null,
    val broadcast: String? = null,
    @Comment("The item given when type is Item.")
    val item: PrizeItem? = null,
)

@Serializable
data class WheelPrize(
    val id: String = "reward",
    @Range(min = 1, max = Int.MAX_VALUE.toLong())
    val weight: Int = 1,
    val slots: List<Int> = emptyList(),
    val actions: List<PrizeAction> = emptyList(),
)

@Serializable
data class PartyTier(
    @Range(min = 5, max = 1_000)
    val votes: Int,
    @NotBlank
    val name: String,
)

@Serializable
data class Webhook(val url: String = "https://example.org", val token: ConfigSecret = Secret("hunter2"))

val shinyDiamond = PrizeItem("diamond", lore = listOf("Shiny"), enchantments = mapOf("unbreaking" to 1))

@Serializable
data class PrizesFile(
    val voteRewards: List<PrizeAction> = listOf(
        PrizeAction(RewardKind.Message, "Thanks for voting"),
        PrizeAction(RewardKind.Item, "diamond", item = shinyDiamond),
    ),
    val siteRewards: Map<String, List<PrizeAction>> = mapOf("minecraftservers" to listOf(PrizeAction(value = "give %player% emerald"))),
    val wheelRewards: List<WheelPrize> = listOf(WheelPrize("emeralds", 40, listOf(1, 2)), WheelPrize("star", 5)),
    val tiers: List<PartyTier> = emptyList(),
    val hooks: List<Webhook> = listOf(Webhook()),
)

/** Editing the entries of lists and maps, and sections that may be null, through fields, collections and edits. */
class ConfigCollectionEditTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("rewards.yml")

    private fun load(): ConfigFile<PrizesFile> = SculkConfig.load<PrizesFile>(file).getOrThrow()

    private fun ConfigFile<PrizesFile>.collection(path: String) = collections().single { it.path == path }

    @Test
    fun `a moved integer keeps its noncanonical placeholder and comment`() {
        file.writeText("slots:\n  - 1\n  - '\${SLOT}' # chosen\n")
        val config = SculkConfig.load<WheelPrize>(file) { environment = { "002" } }.getOrThrow()
        config.update(listOf(ConfigEdit.Move("slots[1]", 0))).getOrThrow()
        assertTrue("'\${SLOT}' # chosen" in file.readText(), file.readText())
        assertEquals(listOf(2, 1), config.reload().getOrThrow().slots)
    }

    @Test
    fun `fields list the settings inside list and map entries, and collections describe the lists and maps`() {
        val config = load()
        val fields = config.fields().associateBy { it.path }
        assertEquals("give %player% emerald", fields.getValue("site-rewards.minecraftservers[0].value").current)
        assertEquals(0.0..1.0, fields.getValue("vote-rewards[1].chance").range)
        assertEquals(ConfigField.Kind.CHOICE, fields.getValue("vote-rewards[0].type").kind)
        assertEquals("diamond", fields.getValue("vote-rewards[1].item.material").current)
        assertEquals("Shiny", fields.getValue("vote-rewards[1].item.lore[0]").current)
        assertEquals(ConfigField.Kind.WHOLE, fields.getValue("vote-rewards[1].item.enchantments.unbreaking").kind)
        assertEquals("2", fields.getValue("wheel-rewards[0].slots[1]").current)
        assertFalse(fields.keys.any { it.startsWith("vote-rewards[0].item.") }, "a null section lists nothing until it is set")
        assertEquals("", fields.getValue("hooks[0].token").current, "a secret in an entry stays masked")

        val wheel = config.collection("wheel-rewards")
        assertEquals(ConfigCollection.Shape.LIST, wheel.shape)
        assertEquals(ConfigCollection.Shape.SECTION, wheel.entryShape)
        assertEquals(listOf("wheel-rewards[0]", "wheel-rewards[1]"), wheel.entries)
        assertEquals("wheel-rewards[2]", wheel.pathOf(2))
        val sites = config.collection("site-rewards")
        assertEquals(ConfigCollection.Shape.MAP, sites.shape)
        assertEquals(ConfigCollection.Shape.LIST, sites.entryShape)
        assertEquals(listOf("minecraftservers"), sites.keys)
        assertEquals(ConfigField.Kind.TEXT, sites.keyKind)
        assertEquals("site-rewards.\"vote.1\"", sites.pathOf("vote.1"))
        val item = config.collection("vote-rewards[0].item")
        assertEquals(ConfigCollection.Shape.SECTION, item.shape)
        assertFalse(item.present)
        assertTrue(config.collection("vote-rewards[1].item").present)
        val slots = config.collection("wheel-rewards[0].slots")
        assertEquals(ConfigCollection.Shape.VALUE, slots.entryShape)
        assertEquals(ConfigField.Kind.WHOLE, slots.entryKind)
        val enchantments = config.collection("vote-rewards[1].item.enchantments")
        assertEquals(ConfigCollection.Shape.MAP, enchantments.shape)
        assertEquals(ConfigField.Kind.WHOLE, enchantments.entryKind)
        val order = config.collections().map { it.path }
        val nested = order.indexOf("site-rewards.minecraftservers")
        assertTrue(order.indexOf("site-rewards") < nested, "a collection comes before those inside it")
    }

    @Test
    fun `a setting inside a list entry is edited in place and keeps the operator's comments`() {
        val config = load()
        val commented = file.readText().replace("weight: 5", "weight: 5 # rare on purpose")
        file.writeText(commented.replace("wheel-rewards:", "# the daily wheel\nwheel-rewards:"))
        config.reload().getOrThrow()
        val updated = config.update(listOf(ConfigEdit.Set("wheel-rewards[1].weight", "7"))).getOrThrow()
        assertEquals(7, updated.wheelRewards[1].weight)
        val text = file.readText()
        assertTrue("weight: 7 # rare on purpose" in text, text)
        assertTrue("# the daily wheel" in text, text)
        assertEquals(updated, SculkConfig.load<PrizesFile>(file).getOrThrow().value)
    }

    @Test
    fun `the map overload addresses list entries by the same paths`() {
        val config = load()
        val updated = config.update(mapOf("site-rewards.minecraftservers[0].value" to "give %player% diamond")).getOrThrow()
        assertEquals("give %player% diamond", updated.siteRewards.getValue("minecraftservers")[0].value)
    }

    @Test
    fun `entries are inserted, copied, moved and removed, and each keeps its own comments`() {
        val config = load()
        file.writeText(file.readText().replace("- id: star", "# the rare one\n  - id: star"))
        config.reload().getOrThrow()
        val updated = config.update(
            listOf(
                ConfigEdit.Insert("wheel-rewards[2]"),
                ConfigEdit.Set("wheel-rewards[2].id", "apple"),
                ConfigEdit.Move("wheel-rewards[1]", 0),
                ConfigEdit.Copy("wheel-rewards[1]", "wheel-rewards[3]"),
                ConfigEdit.Remove("wheel-rewards[1]"),
            ),
        ).getOrThrow()
        assertEquals(listOf("star", "apple", "emeralds"), updated.wheelRewards.map { it.id })
        assertEquals(WheelPrize("apple"), updated.wheelRewards[1], "a new entry takes its class's defaults")
        assertEquals(listOf(1, 2), updated.wheelRewards[2].slots, "a copy holds everything the original held")
        val text = file.readText()
        assertTrue(text.indexOf("# the rare one") < text.indexOf("id: star"), text)
        assertTrue(text.indexOf("id: star") < text.indexOf("id: apple"), text)
        assertEquals(1, Regex("# the rare one").findAll(text).count(), text)
        assertEquals(updated, SculkConfig.load<PrizesFile>(file).getOrThrow().value)
    }

    @Test
    fun `a removed entry takes its comments with it and leaves the next entry's in place`() {
        val config = load()
        file.writeText(file.readText().replace("- id: star", "# the rare one\n  - id: star"))
        config.reload().getOrThrow()
        config.update(listOf(ConfigEdit.Remove("wheel-rewards[0]"))).getOrThrow()
        val text = file.readText()
        assertFalse("id: emeralds" in text, text)
        assertTrue(text.indexOf("# the rare one") < text.indexOf("id: star"), text)
    }

    @Test
    fun `a map of lists gains, renames and loses keys, and a renamed key keeps its comment`() {
        val config = load()
        file.writeText(file.readText().replace("  minecraftservers:", "  # the big list\n  minecraftservers:"))
        config.reload().getOrThrow()
        val updated = config.update(
            listOf(
                ConfigEdit.Insert("site-rewards.\"vote.1\""),
                ConfigEdit.Insert("site-rewards.\"vote.1\"[0]"),
                ConfigEdit.Set("site-rewards.\"vote.1\"[0].value", "say hi"),
                ConfigEdit.Rename("site-rewards.minecraftservers", "mcs"),
                ConfigEdit.Move("site-rewards.\"vote.1\"", 0),
            ),
        ).getOrThrow()
        assertEquals(listOf("vote.1", "mcs"), updated.siteRewards.keys.toList())
        assertEquals("say hi", updated.siteRewards.getValue("vote.1")[0].value)
        val text = file.readText()
        assertTrue(text.indexOf("# the big list") < text.indexOf("mcs:") && "minecraftservers" !in text, text)
        assertEquals(updated, SculkConfig.load<PrizesFile>(file).getOrThrow().value)

        val removed = config.update(listOf(ConfigEdit.Remove("site-rewards.mcs"))).getOrThrow()
        assertEquals(listOf("vote.1"), removed.siteRewards.keys.toList())
    }

    @Test
    fun `a nullable section is set from its defaults and cleared`() {
        val config = load()
        val set = config.update(
            listOf(ConfigEdit.Insert("vote-rewards[0].item"), ConfigEdit.Set("vote-rewards[0].item.material", "emerald")),
        ).getOrThrow()
        assertEquals(PrizeItem("emerald"), set.voteRewards[0].item)
        assertTrue(config.collection("vote-rewards[0].item").present)
        val again = config.check(listOf(ConfigEdit.Insert("vote-rewards[0].item")))
        assertTrue(again is InvalidConfig && again.path == "vote-rewards[0].item", again.toString())

        val cleared = config.update(listOf(ConfigEdit.Clear("vote-rewards[1].item"))).getOrThrow()
        assertNull(cleared.voteRewards[1].item)
        assertEquals(cleared, SculkConfig.load<PrizesFile>(file).getOrThrow().value)
        val required = config.check(listOf(ConfigEdit.Clear("vote-rewards[0].value")))
        assertTrue(required is InvalidConfig && required.path == "vote-rewards[0].value", required.toString())
    }

    @Test
    fun `lists of text and numbers and a map of numbers take entries of their own`() {
        val config = load()
        val updated = config.update(
            listOf(
                ConfigEdit.Insert("vote-rewards[1].item.lore[1]", "Second line"),
                ConfigEdit.Set("vote-rewards[1].item.lore[0]", "First line"),
                ConfigEdit.Insert("wheel-rewards[0].slots[2]", "9"),
                ConfigEdit.Insert("vote-rewards[1].item.enchantments.\"minecraft:sharpness\"", "5"),
                ConfigEdit.Set("vote-rewards[1].item.enchantments.unbreaking", "3"),
            ),
        ).getOrThrow()
        val item = checkNotNull(updated.voteRewards[1].item)
        assertEquals(listOf("First line", "Second line"), item.lore)
        assertEquals(listOf(1, 2, 9), updated.wheelRewards[0].slots)
        assertEquals(mapOf("unbreaking" to 3, "minecraft:sharpness" to 5), item.enchantments)
        assertEquals(updated, SculkConfig.load<PrizesFile>(file).getOrThrow().value)
        val notANumber = config.check(listOf(ConfigEdit.Insert("wheel-rewards[0].slots[0]", "many")))
        assertTrue(notANumber is InvalidConfig && notANumber.path == "wheel-rewards[0].slots[0]", notANumber.toString())
    }

    @Test
    fun `a value out of range inside an entry fails naming its full path, and nothing is written`() {
        val config = load()
        val before = file.readText()
        val failure = config.update(listOf(ConfigEdit.Set("site-rewards.minecraftservers[0].chance", "1.5")))
        assertTrue(failure is InvalidConfig && failure.path == "site-rewards.minecraftservers[0].chance", failure.toString())
        val quoted = config.update(
            listOf(
                ConfigEdit.Insert("site-rewards.\"vote.1\""),
                ConfigEdit.Insert("site-rewards.\"vote.1\"[0]"),
                ConfigEdit.Set("site-rewards.\"vote.1\"[0].chance", "2"),
            ),
        )
        assertTrue(quoted is InvalidConfig && quoted.path == "site-rewards.\"vote.1\"[0].chance", quoted.toString())
        assertEquals(before, file.readText())
    }

    @Test
    fun `an entry whose class has no defaults is completed in the same change set or refused`() {
        val config = load()
        val incomplete = config.check(listOf(ConfigEdit.Insert("tiers[0]")))
        assertTrue(incomplete is InvalidConfig && incomplete.path == "tiers[0].name", incomplete.toString())
        val updated = config.update(listOf(ConfigEdit.Insert("tiers[0]"), ConfigEdit.Set("tiers[0].name", "Small party"))).getOrThrow()
        val expected = listOf(PartyTier(5, "Small party"))
        assertEquals(expected, updated.tiers, "a whole number without a default starts at the bottom of its range")
    }

    @Test
    fun `an edit refuses a change on disk since the file was read`() {
        val config = load()
        val edited = file.readText().replace("weight: 40", "weight: 41")
        file.writeText(edited)
        val failure = config.update(listOf(ConfigEdit.Remove("wheel-rewards[0]")))
        assertTrue(failure is ConfigConflict, failure.toString())
        assertEquals(edited, file.readText())
        assertEquals(2, config.value.wheelRewards.size)
    }

    @Test
    fun `a stale index is refused, and unchanged refuses a list another change reordered`() {
        val config = load()
        val wheel = config.collection("wheel-rewards")
        val past = config.update(listOf(ConfigEdit.Remove("wheel-rewards[2]")))
        assertTrue(past is InvalidConfig && past.path == "wheel-rewards[2]", past.toString())
        val gap = config.check(listOf(ConfigEdit.Insert("wheel-rewards[5]")))
        assertTrue(gap is InvalidConfig && gap.path == "wheel-rewards[5]", gap.toString())

        config.update(listOf(ConfigEdit.Move("wheel-rewards[1]", 0))).getOrThrow()
        val stale = config.update(listOf(wheel.unchanged(), ConfigEdit.Remove("wheel-rewards[0]")))
        assertTrue(stale is InvalidConfig && stale.path == "wheel-rewards", stale.toString())
        assertEquals(listOf("star", "emeralds"), config.value.wheelRewards.map { it.id })
        val fresh = config.collection("wheel-rewards")
        config.update(listOf(fresh.unchanged(), ConfigEdit.Remove("wheel-rewards[0]"))).getOrThrow()
        assertEquals(listOf("emeralds"), config.value.wheelRewards.map { it.id })
    }

    @Test
    fun `concurrent edits of different entries all survive`() {
        val config = load()
        val edits = listOf(
            listOf(ConfigEdit.Set("wheel-rewards[0].weight", "10")),
            listOf(ConfigEdit.Insert("vote-rewards[2]", null), ConfigEdit.Set("vote-rewards[2].value", "say thanks")),
            listOf(ConfigEdit.Rename("site-rewards.minecraftservers", "mcs")),
            listOf(ConfigEdit.Insert("wheel-rewards[1].slots[0]", "4")),
        )
        val start = CountDownLatch(1)
        val results = CopyOnWriteArrayList<SculkResult<PrizesFile>>()
        val threads = edits.map { change ->
            thread {
                start.await()
                results += config.update(change)
            }
        }
        start.countDown()
        threads.forEach { it.join(TIMEOUT_MILLIS) }
        assertTrue(results.size == edits.size && results.all { it is SculkResult.Success }, results.toString())
        val value = config.value
        assertEquals(10, value.wheelRewards[0].weight)
        assertEquals("say thanks", value.voteRewards[2].value)
        assertEquals(setOf("mcs"), value.siteRewards.keys)
        assertEquals(listOf(4), value.wheelRewards[1].slots)
        assertEquals(value, SculkConfig.load<PrizesFile>(file).getOrThrow().value)
    }

    @Test
    fun `inserted text and keys are literal and never read the environment`() {
        val environment = mapOf("SECRET" to "s3cret")
        val config = SculkConfig.load<PrizesFile>(file) { this.environment = environment::get }.getOrThrow()
        val updated = config.update(
            listOf(
                ConfigEdit.Insert("vote-rewards[1].item.lore[0]", "\${SECRET}"),
                ConfigEdit.Insert("site-rewards.\"\${SECRET}\""),
            ),
        ).getOrThrow()
        assertEquals("\${SECRET}", checkNotNull(updated.voteRewards[1].item).lore[0])
        assertTrue("\${SECRET}" in updated.siteRewards.keys)
        val text = file.readText()
        assertFalse("s3cret" in text, text)
        assertEquals(updated, SculkConfig.load<PrizesFile>(file) { this.environment = environment::get }.getOrThrow().value)
    }

    @Test
    fun `a check and a preview of edits write nothing, and the preview lists a new entry's settings`() {
        val config = load()
        val before = file.readText()
        val edits = listOf(ConfigEdit.Insert("wheel-rewards[0]"), ConfigEdit.Set("wheel-rewards[0].weight", "0"))
        val refused = config.check(edits)
        assertTrue(refused is InvalidConfig && refused.path == "wheel-rewards[0].weight", refused.toString())
        val fields = config.fields(edits).getOrThrow().associateBy { it.path }
        assertEquals("0", fields.getValue("wheel-rewards[0].weight").current, "a preview shows a value as entered")
        assertEquals("emeralds", fields.getValue("wheel-rewards[1].id").current)
        assertEquals(3, config.collections(edits).getOrThrow().single { it.path == "wheel-rewards" }.size)
        val unknown = config.fields(listOf(ConfigEdit.Set("wheel-rewards[0].colour", "red")))
        assertTrue(unknown is InvalidConfig && unknown.path == "wheel-rewards[0].colour", unknown.toString())
        assertEquals(before, file.readText())
        assertEquals(2, config.value.wheelRewards.size)
    }

    @Test
    fun `a placeholder the file reads stays a placeholder in a preview after entries move`() {
        file.writeText("wheel-rewards:\n  - id: \${PRIZE}\n    weight: 3\n")
        val environment = mapOf("PRIZE" to "s3cret")
        val config = SculkConfig.load<PrizesFile>(file) { this.environment = environment::get }.getOrThrow()
        val fields = config.fields(listOf(ConfigEdit.Insert("wheel-rewards[0]"))).getOrThrow().associateBy { it.path }
        assertEquals("\${PRIZE}", fields.getValue("wheel-rewards[1].id").current)
        assertTrue(fields.getValue("wheel-rewards[1].id").fromEnvironment)
        assertFalse(fields.values.any { "s3cret" in it.current })

        config.update(listOf(ConfigEdit.Insert("wheel-rewards[0]"))).getOrThrow()
        val text = file.readText()
        assertTrue("id: \${PRIZE}" in text, "the moved entry keeps its placeholder: $text")
        assertFalse("s3cret" in text, text)
    }

    @Test
    fun `paths quote the keys that are not plain names and read back the same`() {
        val samples = listOf(
            "wheel-rewards[2].weight",
            "site-rewards.\"vote.1\"[0].chance",
            "enchantments.\"minecraft:sharpness\"",
            "a.\"say \\\"hi\\\" \\\\ there\"",
            "\"\"",
        )
        samples.forEach { path -> assertEquals(path, ConfigPaths.format(checkNotNull(ConfigPaths.parse(path)) { path })) }
        assertEquals(listOf(Step.Key("site-rewards"), Step.Key("vote-1")), ConfigPaths.parse("site-rewards.\"vote-1\""))
        listOf("", "[0]", "a.", "a[", "a[x]", "a b", "a.\"open", "a\"b\"").forEach { assertNull(ConfigPaths.parse(it), it) }
    }

    private companion object {
        const val TIMEOUT_MILLIS = 5_000L
    }
}
