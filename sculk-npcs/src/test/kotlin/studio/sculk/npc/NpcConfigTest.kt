package studio.sculk.npc

import kotlinx.serialization.Serializable
import org.bukkit.Material
import org.bukkit.inventory.MainHand
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.config.SculkConfig
import studio.sculk.getOrThrow
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.milliseconds

class NpcConfigTest {
    @Serializable
    data class Settings(val guide: NpcConfig = NpcConfig())

    private val yaml = """
        guide:
          name: "<primary>Guide"
          description: "<muted>Right-click me"
          skin: { player: 069a79f4-44e9-4726-a5be-fca90e38aaf5 }
          pose: sneaking
          main-hand: left
          equipment:
            main-hand: { material: compass, glint: true }
            head: { material: "minecraft:golden_helmet", model: "myplugin:crown" }
          look-range: 8
          click-cooldown-millis: 500
          right-click: open-guide
    """.trimIndent()

    // Unit tests have no registry, so every material counts as an item and every spec as valid.
    private fun bind(config: NpcConfig, build: ConfigNpcBuilder.() -> Unit = {}) =
        npcFrom(config, { true }, { SculkResult.success(it) }, build)

    private fun load(dir: Path, text: String = yaml): NpcConfig {
        val file = dir.resolve("npcs.yml")
        file.writeText(text)
        return SculkConfig.load<Settings>(file).getOrThrow().value.guide
    }

    @Test
    fun `an NPC read from a config file wears what it names and runs the action code bound`(@TempDir dir: Path) {
        val spec = bind(load(dir)) { action("open-guide") {} }.getOrThrow()
        assertEquals("<primary>Guide", spec.name?.template)
        assertEquals("<muted>Right-click me", spec.description?.template)
        assertEquals(UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5"), (spec.skin as Skin.OfPlayer).uuid)
        assertEquals(NpcPose.SNEAKING, spec.pose)
        assertEquals(MainHand.LEFT, spec.mainHand)
        assertEquals(Material.COMPASS, spec.equipment[NpcSlot.MAIN_HAND]?.type)
        assertEquals(Material.GOLDEN_HELMET, spec.equipment[NpcSlot.HEAD]?.type)
        assertEquals(8.0, spec.lookAt?.range)
        assertEquals(500.milliseconds, spec.clickCooldown)
        assertNull(spec.onLeftClick)
        assertNotNull(spec.onRightClick)
    }

    @Test
    fun `a file naming an action no handler is bound to is refused with the field to fix`(@TempDir dir: Path) {
        val refused = bind(load(dir)) { action("talk") {} }
        assertTrue(refused is SculkFailure.InvalidInput && refused.location == "npc config right-click") { "$refused" }
        assertEquals("open-guide", (refused as SculkFailure.InvalidInput).received)
    }

    @Test
    fun `an unknown pose, slot, material, skin or range is refused rather than guessed`() {
        val cases = mapOf(
            NpcConfig(pose = "flying") to "pose",
            NpcConfig(mainHand = "both") to "main-hand",
            NpcConfig(equipment = mapOf("belt" to NpcItemConfig("stone"))) to "equipment",
            NpcConfig(equipment = mapOf("head" to NpcItemConfig("not_a_thing"))) to "equipment.head.material",
            NpcConfig(equipment = mapOf("head" to NpcItemConfig("air"))) to "equipment.head.material",
            NpcConfig(skin = NpcSkinConfig(player = "steve")) to "skin.player",
            NpcConfig(skin = NpcSkinConfig(player = UUID.randomUUID().toString(), textures = "e30=")) to "skin",
            NpcConfig(lookRange = 64.0) to "look-range",
            NpcConfig(clickCooldown = (-1).milliseconds) to "click-cooldown",
        )
        cases.forEach { (config, field) ->
            val refused = bind(config)
            assertTrue(refused is SculkFailure.InvalidInput && refused.location == "npc config $field") { "$config gave $refused" }
        }
    }

    @Test
    fun `an empty config is the default NPC and code can add to it`() {
        val spec = bind(NpcConfig()) { npc { name("<value>Shop") } }.getOrThrow()
        assertEquals(Skin.Default, spec.skin)
        assertEquals(NpcPose.STANDING, spec.pose)
        assertEquals("<value>Shop", spec.name?.template)
        assertTrue(spec.equipment.isEmpty())
    }
}
