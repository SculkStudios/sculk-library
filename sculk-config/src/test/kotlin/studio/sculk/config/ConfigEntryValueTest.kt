@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.modules.SerializersModule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.Path
import kotlin.io.path.readText

@Serializable
private data class TypedEntries(
    val numbers: List<Int> = listOf(7),
    val empty: List<Int> = emptyList(),
    val names: List<List<String>> = emptyList(),
    val nested: Map<String, List<Int>>? = emptyMap(),
    val coins: List<@Contextual Coins> = emptyList(),
)

/** Reading and replacing whole entries by their type: what an editor's hooks for an entry's icon and an item need. */
class ConfigEntryValueTest {
    @TempDir
    lateinit var directory: Path

    private fun load(): ConfigFile<PrizesFile> = SculkConfig.load<PrizesFile>(directory.resolve("rewards.yml")).getOrThrow()

    @Test
    fun `nested contextual types match their registered serializer and recursive sections terminate`() {
        val entries = SculkConfig.load<TypedEntries>(directory.resolve("entries.yml")) {
            serializers = SerializersModule { contextual(Coins::class, CoinsSerializer) }
        }.getOrThrow()
        assertTrue(entries.holds("coins", ListSerializer(CoinsSerializer)))
        assertFalse(entries.holds("coins", ListSerializer(String.serializer())))
        val tree = SculkConfig.load<Tree>(directory.resolve("tree.yml")).getOrThrow()
        assertTrue(tree.holds("children", ListSerializer(Tree.serializer()).nullable))
    }

    @Test
    fun `collection types include nested arguments and ignore only outer nullability`() {
        val config = SculkConfig.load<TypedEntries>(directory.resolve("entries.yml")).getOrThrow()
        val strings = ListSerializer(String.serializer())
        val ints = ListSerializer(Int.serializer())
        for (path in listOf("numbers", "empty")) {
            assertTrue(config.holds(path, ints.nullable))
            assertFalse(config.holds(path, ListSerializer(Int.serializer().nullable)))
            assertFalse(config.holds(path, strings))
            assertTrue(config.get(path, strings) is InvalidConfig)
            assertTrue(config.check(listOf(ConfigEdit.Replace(path, strings, listOf("8")))) is InvalidConfig)
            assertTrue(config.check(listOf(ConfigEdit.Copy(path, "names[0]"))) is InvalidConfig)
        }
        assertTrue(config.holds("nested", MapSerializer(String.serializer(), ints)))
        assertFalse(config.holds("nested", MapSerializer(String.serializer(), strings)))
        assertFalse(config.holds("nested", MapSerializer(Int.serializer(), ints)))
        assertTrue(config.get("nested", MapSerializer(String.serializer(), strings)) is InvalidConfig)
    }

    @Test
    fun `get reads an entry as its type, after the edits given and without saving them`() {
        val config = load()
        assertEquals(WheelPrize("star", 5), config.get("wheel-rewards[1]", WheelPrize.serializer()).getOrThrow())
        val edits = listOf(ConfigEdit.Insert("wheel-rewards[0]"), ConfigEdit.Set("wheel-rewards[0].id", "coal"))
        assertEquals("coal", config.get("wheel-rewards[0]", WheelPrize.serializer(), edits).getOrThrow().id)
        assertEquals("emeralds", config.value.wheelRewards[0].id)
    }

    @Test
    fun `get refuses a place that holds another type, or nothing`() {
        val config = load()
        assertTrue(config.get("wheel-rewards[0]", PrizeAction.serializer()) is SculkFailure)
        assertTrue(config.get("wheel-rewards[7]", WheelPrize.serializer()) is SculkFailure)
    }

    @Test
    fun `holds answers from the type alone, so the entries of an empty list are known`() {
        val config = load()
        assertTrue(config.holds("tiers[0]", PartyTier.serializer()), "tiers is empty, its entries are still party tiers")
        assertTrue(config.holds("vote-rewards[0].item", PrizeItem.serializer()), "a section that may be null holds its type")
        assertFalse(config.holds("tiers[0]", WheelPrize.serializer()))
        assertFalse(config.holds("nothing-here", WheelPrize.serializer()))
    }

    @Test
    fun `keysOf lists a section's keys in the order its class declares them, empty collections included`() {
        val config = load()
        assertEquals(listOf("vote-rewards", "site-rewards", "wheel-rewards", "tiers", "hooks"), config.keysOf(""))
        assertEquals(listOf("votes", "name"), config.keysOf("tiers[0]"))
        assertEquals(emptyList<String>(), config.keysOf("wheel-rewards"), "a list is not a section")
    }

    @Test
    fun `replace writes a whole entry from a value, keeping its text literal`() {
        val config = load()
        val item = PrizeItem("gold_ingot", 3, listOf("\${HOME}"))
        config.update(listOf(ConfigEdit.Replace("vote-rewards[1].item", PrizeItem.serializer(), item))).getOrThrow()
        assertEquals(item, config.value.voteRewards[1].item)
        assertTrue("\$\${HOME}" in config.path.readText(), "a placeholder in the value is escaped, never read")
        assertEquals(item, load().value.voteRewards[1].item)
    }

    @Test
    fun `replace refuses a value of another type, and null where the place must be set`() {
        val config = load()
        val wrong = config.check(listOf(ConfigEdit.Replace("wheel-rewards[0]", PrizeItem.serializer(), PrizeItem())))
        assertTrue((wrong as SculkFailure).message.contains("wheel-rewards[0]"))
        val prize: WheelPrize? = null
        val empty = config.check(listOf(ConfigEdit.Replace("wheel-rewards[0]", WheelPrize.serializer().nullable, prize)))
        assertTrue(empty is SculkFailure)
    }
}
