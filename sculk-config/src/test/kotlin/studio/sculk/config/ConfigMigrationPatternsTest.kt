@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class PatternIcon(val material: String = "stone", val amount: Int = 1)

@Serializable
data class PatternButton(val icon: PatternIcon = PatternIcon(), val command: String = "")

@Serializable
data class PatternMenu(val icon: PatternIcon = PatternIcon(), val buttons: List<PatternButton> = emptyList(), val size: Int = 27)

@Serializable
data class PatternMenus(val menus: Map<String, PatternMenu> = emptyMap(), val limits: List<Int> = emptyList())

/** Migration paths that reach many values: wildcards over keys and items, any depth, and typed values set. */
class ConfigMigrationPatternsTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("menus.yml")

    // Version 1 wrote an icon as its material alone.
    private val legacy =
        """
        |config-version: 1
        |menus:
        |  main:
        |    # The main menu's icon.
        |    icon: diamond
        |    buttons:
        |      - icon: emerald
        |        command: vote
        |      - icon: gold_ingot
        |        command: top
        |  shop:
        |    icon: chest
        |
        """.trimMargin()

    private fun upgraded(change: MigrationBuilder.() -> Unit): PatternMenus {
        file.writeText(legacy)
        return SculkConfig.load<PatternMenus>(file) {
            version = 2
            migration(from = 1, change)
        }.getOrThrow().value
    }

    private val wrapped: (Any?) -> Any? = { material -> mapOf("material" to material) }

    @Test
    fun `a star changes the value under every key of a map`() {
        val value = upgraded {
            transform("menus.*.icon", wrapped)
            transform("menus.*.buttons[*].icon", wrapped)
        }
        assertEquals(PatternIcon("diamond"), value.menus.getValue("main").icon)
        assertEquals(PatternIcon("chest"), value.menus.getValue("shop").icon)
        assertTrue("# The main menu's icon." in file.readText(), "comments on a transformed key stay")
    }

    @Test
    fun `a starred index changes every item of a list, and a number one item`() {
        val value = upgraded {
            transform("menus.*.icon", wrapped)
            transform("menus.main.buttons[*].icon", wrapped)
            transform("menus.main.buttons[1].command") { "vote top" }
        }
        val buttons = value.menus.getValue("main").buttons
        assertEquals(listOf(PatternIcon("emerald"), PatternIcon("gold_ingot")), buttons.map { it.icon })
        assertEquals(listOf("vote", "vote top"), buttons.map { it.command })
    }

    @Test
    fun `transformAll changes every key of that name at any depth`() {
        val value = upgraded { transformAll("icon", wrapped) }
        assertEquals(PatternIcon("diamond"), value.menus.getValue("main").icon)
        assertEquals(listOf(PatternIcon("emerald"), PatternIcon("gold_ingot")), value.menus.getValue("main").buttons.map { it.icon })
        assertEquals(PatternIcon("chest"), value.menus.getValue("shop").icon)
    }

    @Test
    fun `a pattern that reaches nothing changes nothing and is left out of the plan`() {
        file.writeText(legacy)
        val plan = SculkConfig.plan<PatternMenus>(file) {
            version = 2
            migration(from = 1) {
                transform("menus.*.icon", wrapped)
                transform("menus.*.buttons[*].icon", wrapped)
                transform("menus.*.missing") { "never" }
            }
        }.getOrThrow()
        val transformed = plan.changes.filterIsInstance<ConfigChange.Transformed>().map { it.path }
        assertEquals(listOf("menus.*.icon", "menus.*.buttons[*].icon"), transformed)
    }

    @Test
    fun `a value a pattern reached that cannot change fails the load at its own path`() {
        file.writeText(legacy)
        val failure = SculkConfig.load<PatternMenus>(file) {
            version = 2
            migration(from = 1) { transform("menus.*.icon") { error("no") } }
        }
        assertInstanceOf(SculkFailure::class.java, failure)
        assertTrue("menus.main.icon" in (failure as SculkFailure).message, failure.message)
    }

    @Test
    fun `a path that is not one is refused when the migration is declared`() {
        assertThrows<IllegalArgumentException> { MigrationBuilder().transform("menus.**") { it } }
        assertThrows<IllegalArgumentException> { MigrationBuilder().transform("menus[x]") { it } }
    }

    @Test
    fun `a typed set writes numbers, lists and sections as the file would`() {
        val value = upgraded {
            transformAll("icon", wrapped)
            set("menus.shop.size", 54)
            set("limits", listOf(1, 2, 3))
            set("menus.extra", mapOf("size" to 9))
            set("menus.shop.buttons", emptyList<Any>())
        }
        assertEquals(54, value.menus.getValue("shop").size)
        assertEquals(listOf(1, 2, 3), value.limits)
        assertEquals(9, value.menus.getValue("extra").size)
        assertTrue("size: 54" in file.readText())
    }

    @Test
    fun `a typed set of a value a file cannot hold is refused when the migration is declared`() {
        assertThrows<IllegalArgumentException> { MigrationBuilder().set("when", java.time.Instant.EPOCH) }
    }
}
