package studio.sculk.scene

import kotlinx.serialization.Serializable
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.block.data.BlockData
import org.bukkit.entity.Display
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.config.SculkConfig
import studio.sculk.getOrThrow
import java.lang.reflect.Proxy
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.milliseconds

class SceneConfigTest {
    @Serializable
    data class Settings(val rewards: SceneConfig = SceneConfig())

    private val yaml = """
        rewards:
          teleport-ticks: 3
          nodes:
            - { id: title, type: text, text: "<primary>Daily rewards", offset: [0, 0.6, 0], background: "#80000000" }
            - { id: info, type: lines, lines: ["<muted>Streak", "<muted>Click to claim"], per-viewer: true, spacing: 0.3 }
            - { id: chest, type: item, material: chest, scale: [0.5], billboard: vertical }
            - { id: base, type: block, state: "minecraft:oak_slab[type=bottom]", offset: [0, -1, 0] }
            - { id: claim, type: interaction, width: 1, height: 1.2, click-cooldown-millis: 500, action: claim }
    """.trimIndent()

    // Unit tests have no registry: every material is an item, every spec valid, and a block state is kept as written.
    private fun bind(config: SceneConfig, build: ConfigSceneBuilder.() -> Unit = {}) =
        sceneFrom(config, { true }, { SculkResult.success(it) }, ::blockData, build)

    private fun blockData(state: String): BlockData? = if (!state.startsWith("minecraft:")) {
        null
    } else {
        Proxy.newProxyInstance(BlockData::class.java.classLoader, arrayOf(BlockData::class.java)) { _, method, _ ->
            if (method.name == "getAsString") state else null
        } as BlockData
    }

    private fun load(dir: Path): SceneConfig {
        val file = dir.resolve("scenes.yml")
        file.writeText(yaml)
        return SculkConfig.load<Settings>(file).getOrThrow().value.rewards
    }

    @Test
    fun `a scene read from a config file places its nodes and binds each action to its interaction`(@TempDir dir: Path) {
        val claims = mutableListOf<String>()
        val configured = bind(load(dir)) { action("claim") { claims += "claimed" } }.getOrThrow()
        val spec = configured.spec
        assertEquals(3, spec.teleportTicks)
        assertEquals(listOf("title", "info.0", "info.1", "chest", "base", "claim"), spec.nodes.map { it.id })
        val title = spec.requireNode("title") as TextNode
        assertEquals("<primary>Daily rewards", title.text)
        assertEquals(Vec3(0f, 0.6f, 0f), title.display.transform.translation)
        assertEquals(Color.fromARGB(0x80, 0, 0, 0), title.style.background)
        val second = spec.requireNode("info.1") as TextNode
        assertTrue(second.perViewer)
        assertEquals(-0.3f, second.display.transform.translation.y, 1e-6f)
        val chest = spec.requireNode("chest") as ItemNode
        assertEquals(Material.CHEST, chest.item.type)
        assertEquals(Vec3.of(0.5f), chest.display.transform.scale)
        assertEquals(Display.Billboard.VERTICAL, chest.display.billboard)
        assertEquals("minecraft:oak_slab[type=bottom]", (spec.requireNode("base") as BlockNode).state)
        val claim = spec.requireNode("claim") as InteractionNode
        assertEquals(500.milliseconds, claim.clickCooldown)
        assertEquals(setOf("claim"), configured.actionNodes)
    }

    @Test
    fun `a file naming an action no handler is bound to is refused with the node to fix`(@TempDir dir: Path) {
        val refused = bind(load(dir)) { action("open") {} }
        assertTrue(refused is SculkFailure.InvalidInput && refused.location == "scene config nodes.claim.action") { "$refused" }
    }

    @Test
    fun `nodes a client or the scene would refuse are refused rather than guessed`() {
        val cases = mapOf(
            SceneConfig(teleportTicks = 60) to "teleport-ticks",
            SceneConfig(nodes = listOf(SceneNodeConfig(type = "text"))) to "nodes[0].id",
            SceneConfig(nodes = listOf(SceneNodeConfig("a"), SceneNodeConfig("a"))) to "nodes.a.id",
            SceneConfig(nodes = listOf(SceneNodeConfig("a", type = "cloud"))) to "nodes.a.type",
            SceneConfig(nodes = listOf(SceneNodeConfig("a", offset = listOf(1f, 2f)))) to "nodes.a.offset",
            SceneConfig(nodes = listOf(SceneNodeConfig("a", scale = listOf(1f, 2f)))) to "nodes.a.scale",
            SceneConfig(nodes = listOf(SceneNodeConfig("a", billboard = "sideways"))) to "nodes.a.billboard",
            SceneConfig(nodes = listOf(SceneNodeConfig("a", alignment = "justify"))) to "nodes.a.alignment",
            SceneConfig(nodes = listOf(SceneNodeConfig("a", background = "red"))) to "nodes.a.background",
            SceneConfig(nodes = listOf(SceneNodeConfig("a", type = "lines"))) to "nodes.a.lines",
            SceneConfig(nodes = listOf(SceneNodeConfig("a", type = "item", material = "air"))) to "nodes.a.material",
            SceneConfig(nodes = listOf(SceneNodeConfig("a", type = "block", state = "oak_slab["))) to "nodes.a.state",
            SceneConfig(nodes = listOf(SceneNodeConfig("a", action = "claim"))) to "nodes.a.action",
            SceneConfig(nodes = listOf(SceneNodeConfig("a", type = "interaction", width = -1f))) to "scene",
        )
        cases.forEach { (config, field) ->
            val refused = bind(config) { action("claim") {} }
            assertTrue(refused is SculkFailure.InvalidInput && refused.location == "scene config $field") { "$config gave $refused" }
        }
    }
}
