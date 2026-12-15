@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class VoteButton(val command: String = "", val enabled: Boolean = true)

@Serializable
data class VoteMenu(
    @MergeDefaults
    val buttons: Map<String, VoteButton> = linkedMapOf("vote" to VoteButton("vote"), "top" to VoteButton("vote top")),
)

@Serializable
data class VoteSiteSettings(
    val port: Int = 8192,
    @MergeDefaults
    val sites: Map<String, String> = linkedMapOf("planet" to "https://planet.example", "servers" to "https://servers.example"),
    val aliases: Map<String, String> = linkedMapOf("v" to "vote"),
    val menu: VoteMenu = VoteMenu(),
    val tiers: List<VoteMenu> = listOf(VoteMenu()),
)

@Serializable
data class UnmergeableSites(val port: Int, @MergeDefaults val sites: Map<String, String> = emptyMap())

/** Maps marked MergeDefaults gain the entries a plugin ships without losing what the operator wrote. */
class ConfigMergeDefaultsTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("votes.yml")

    @Test
    fun `shipped entries the file lacks are added on load and written, and the operator's entries are kept`() {
        file.writeText("sites:\n  mine: https://mine.example\n  planet: https://moved.example\n")
        val config = SculkConfig.load<VoteSiteSettings>(file).getOrThrow()
        assertEquals(
            linkedMapOf("mine" to "https://mine.example", "planet" to "https://moved.example", "servers" to "https://servers.example"),
            config.value.sites,
        )
        assertTrue("servers: https://servers.example" in file.readText(), file.readText())
        assertTrue("planet: https://moved.example" in file.readText())
    }

    @Test
    fun `a map without the mark keeps exactly the operator's entries`() {
        file.writeText("aliases:\n  x: shop\n")
        val config = SculkConfig.load<VoteSiteSettings>(file).getOrThrow()
        assertEquals(mapOf("x" to "shop"), config.value.aliases)
    }

    @Test
    fun `a marked map inside a section is merged entry by entry, keeping the operator's values`() {
        file.writeText("menu:\n  buttons:\n    vote:\n      command: vote now\n      enabled: false\n")
        val config = SculkConfig.load<VoteSiteSettings>(file).getOrThrow()
        assertEquals(
            linkedMapOf("vote" to VoteButton("vote now", enabled = false), "top" to VoteButton("vote top")),
            config.value.menu.buttons,
        )
    }

    @Test
    fun `a marked map inside a list entry is left as written`() {
        file.writeText("tiers:\n  - buttons:\n      vote:\n        command: vote\n")
        val config = SculkConfig.load<VoteSiteSettings>(file).getOrThrow()
        assertEquals(setOf("vote"), config.value.tiers.single().buttons.keys)
    }

    @Test
    fun `a shipped key the operator deleted comes back on the next load`() {
        SculkConfig.load<VoteSiteSettings>(file).getOrThrow()
        file.writeText(file.readText().replace("  servers: https://servers.example\n", ""))
        assertFalse("servers:" in file.readText())
        val config = SculkConfig.load<VoteSiteSettings>(file).getOrThrow()
        assertEquals("https://servers.example", config.value.sites["servers"])
    }

    @Test
    fun `a plan lists each entry a load would add`() {
        file.writeText("sites:\n  planet: https://planet.example\n")
        val config = SculkConfig.load<VoteSiteSettings>(file).getOrThrow()
        file.writeText("sites:\n  planet: https://planet.example\n")
        val added = config.plan().getOrThrow().changes.filterIsInstance<ConfigChange.Added>()
        assertTrue(added.any { it.path == "sites.servers" && it.value == "https://servers.example" }, added.toString())
    }

    @Test
    fun `a key written as a placeholder counts as the shipped key it resolves to`() {
        file.writeText("sites:\n  \${SITE}: https://mine.example\n")
        val environment = mapOf("SITE" to "planet")
        val config = SculkConfig.load<VoteSiteSettings>(file) { this.environment = environment::get }.getOrThrow()
        assertEquals(setOf("planet", "servers"), config.value.sites.keys)
        assertEquals("https://mine.example", config.value.sites["planet"])
    }

    @Test
    fun `a type without a default for every property cannot merge and says why`() {
        file.writeText("port: 1\nsites: {}\n")
        val thrown = assertThrows<IllegalStateException> { SculkConfig.load<UnmergeableSites>(file) }
        assertTrue("needs a valid default for every property" in thrown.message.orEmpty(), thrown.message)
    }
}
