@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation

import org.bukkit.World
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import java.lang.reflect.Proxy

/** Which layout each player's rules choose. */
class HudRulesTest {
    private fun player(world: String, vararg permissions: String, level: Int = 0): Player {
        val inWorld = Proxy.newProxyInstance(World::class.java.classLoader, arrayOf(World::class.java)) { _, method, _ ->
            if (method.name == "getName") world else error("unexpected ${method.name}")
        } as World
        return Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getWorld" -> inWorld
                "hasPermission" -> args[0] in permissions
                "getLevel" -> level
                else -> error("unexpected ${method.name}")
            }
        } as Player
    }

    private val lobby = hud { actionBar("Lobby") }
    private val staff = hud { actionBar("Staff") }
    private val veteran = hud { actionBar("Veteran") }

    private val rules = hudRules {
        rule(lobby) { world("lobby", "hub") }
        rule(staff, priority = 10) { permission("hud.staff") }
        rule(veteran) { condition { it.level >= 30 } }
    }

    @Test
    fun `the matching rule of highest priority wins, and the first declared among equals`() {
        assertSame(staff, rules.layoutFor(player("lobby", "hud.staff")))
        assertSame(lobby, rules.layoutFor(player("hub", level = 40)), "lobby is declared before veteran")
        assertSame(veteran, rules.layoutFor(player("survival", level = 40)))
    }

    @Test
    fun `a player no rule matches sees no layout`() {
        assertNull(rules.layoutFor(player("survival", level = 5)))
    }

    @Test
    fun `every selector of a rule must hold`() {
        val both = hudRules {
            rule(staff) {
                world("lobby")
                permission("hud.staff")
            }
        }
        assertNull(both.layoutFor(player("survival", "hud.staff")))
        assertNull(both.layoutFor(player("lobby")))
        assertSame(staff, both.layoutFor(player("lobby", "hud.staff")))
    }

    @Test
    fun `a blank permission is refused`() {
        assertThrows<IllegalArgumentException> { hudRules { rule(staff) { permission(" ") } } }
    }
}
