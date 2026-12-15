@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.Contextual
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.SerializersModule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** A type that reads its own shape: a reward is any section with a kind, kept as the plain values it holds. */
class Reward(val values: Map<String, Any?>)

object RewardSerializer : KSerializer<Reward> {
    override val descriptor: SerialDescriptor = ConfigSection.descriptor

    override fun deserialize(decoder: Decoder): Reward {
        val section = decoder.decodeSerializableValue(ConfigSection)
        require("kind" in section) { "a reward with a kind" }
        return Reward(section)
    }

    override fun serialize(encoder: Encoder, value: Reward) = encoder.encodeSerializableValue(ConfigSection, value.values)
}

@Serializable
data class Rewards(@Contextual val daily: Reward = Reward(mapOf("kind" to "coins", "amount" to 5L)))

class ConfigSectionTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("rewards.yml")
    private val rewardSerializers = SerializersModule { contextual(Reward::class, RewardSerializer) }

    @Test
    fun `migration and save retain a scalar's new kind even when its text is unchanged`() {
        val original = mapOf("kind" to "coins", "amount" to 42L, "quoted" to "42", "glow" to true)
        val changed = mapOf("kind" to "coins", "amount" to "42", "quoted" to 42L, "glow" to "true")
        file.writeText("daily:\n  kind: 'coins'\n  amount: 42 # amount\n  quoted: '42'\n  glow: true # show\n")
        val options: ConfigOptions<Rewards>.() -> Unit = {
            serializers = rewardSerializers
            version = 2
            migration(1) { transform("daily") { changed } }
        }
        val config = SculkConfig.load(file, options).getOrThrow()
        assertEquals(changed, config.value.daily.values)
        assertEquals(changed, config.reload().getOrThrow().daily.values)
        assertTrue("amount: '42' # amount" in file.readText(), file.readText())
        config.save(Rewards(Reward(original))).getOrThrow()
        assertEquals(original, SculkConfig.load(file, options).getOrThrow().value.daily.values)
        assertTrue("glow: true # show" in file.readText())
        assertTrue("kind: 'coins'" in file.readText())
    }

    @Test
    fun `a section reads as plain values in file order, with placeholders resolved`() {
        file.writeText(
            "daily:\n  kind: item\n  amount: 3\n  chance: 0.5\n  glow: true\n  note: null\n  quoted: '12'\n" +
                "  owner: \${OWNER}\n  lore: [a, b]\n  nested:\n    deep: 1\n",
        )
        val rewards = SculkConfig.load<Rewards>(file) {
            serializers = rewardSerializers
            environment = { if (it == "OWNER") "Daisy" else null }
        }.getOrThrow().value
        val expected = mapOf(
            "kind" to "item",
            "amount" to 3L,
            "chance" to 0.5,
            "glow" to true,
            "note" to null,
            "quoted" to "12",
            "owner" to "Daisy",
            "lore" to listOf("a", "b"),
            "nested" to mapOf("deep" to 1L),
        )
        assertEquals(expected, rewards.daily.values)
        assertEquals(expected.keys.toList(), rewards.daily.values.keys.toList())
    }

    @Test
    fun `a section is written as a section and reads back the same`() {
        SculkConfig.load<Rewards>(file) { serializers = rewardSerializers }.getOrThrow()
        assertTrue("daily:\n  kind: coins\n  amount: 5" in file.readText().replace("\r\n", "\n"), file.readText())
        val config = SculkConfig.load<Rewards>(file) { serializers = rewardSerializers }.getOrThrow()
        val saved = Reward(mapOf("kind" to "item", "chance" to 0.25, "lore" to listOf("x", "1"), "nested" to mapOf("on" to false)))
        config.save(Rewards(saved)).getOrThrow()
        assertEquals(saved.values, SculkConfig.load<Rewards>(file) { serializers = rewardSerializers }.getOrThrow().value.daily.values)
    }

    @Test
    fun `what the type refuses and what is not a section are reported at the key`() {
        file.writeText("daily:\n  amount: 3\n")
        val refused = SculkConfig.load<Rewards>(file) { serializers = rewardSerializers }
        assertEquals("a reward with a kind", (refused as InvalidConfig).expected)
        assertEquals("daily", refused.path)
        file.writeText("daily: coins\n")
        val scalar = SculkConfig.load<Rewards>(file) { serializers = rewardSerializers }
        assertEquals("a section", (scalar as InvalidConfig).expected)
    }
}
