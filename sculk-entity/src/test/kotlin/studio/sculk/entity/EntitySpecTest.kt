package studio.sculk.entity

import com.destroystokyo.paper.entity.ai.GoalType
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.entity.ArmorStand
import org.bukkit.entity.Mob
import org.bukkit.entity.Zombie
import org.bukkit.inventory.EquipmentSlot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.item.item
import studio.sculk.pdc.PdcCodec
import studio.sculk.pdc.PdcKey
import studio.sculk.text.Text

/** Specs are built and checked without a server; `integration-tests/entity` spawns them on real ones. */
class EntitySpecTest {
    private val plain = PlainTextComponentSerializer.plainText()
    private val owner = PdcKey(NamespacedKey("test", "owner"), PdcCodec.STRING)
    private val wander = mobGoal<Mob>(NamespacedKey("test", "wander"), GoalType.MOVE) {}

    @Test
    fun `an empty spec is a plain, mortal, unsaved entity with its AI on`() {
        val spec = entity<Zombie>()
        assertSame(Zombie::class.java, spec.type)
        assertNull(spec.name)
        assertFalse(spec.nameVisible)
        assertFalse(spec.glowing)
        assertTrue(spec.gravity)
        assertFalse(spec.silent)
        assertFalse(spec.invulnerable)
        assertFalse(spec.persistent)
        assertFalse(spec.randomized)
        assertTrue(spec.ai)
        assertTrue(spec.attributes.isEmpty())
        assertTrue(spec.equipment.isEmpty())
        assertTrue(spec.data.isEmpty())
        assertTrue(spec.goals.isEmpty())
        assertTrue(spec.removedGoals.isEmpty())
    }

    @Test
    fun `values reach the name as plain text and never as markup`() {
        val spec = entity<ArmorStand> { name("<gold>Guard <who>", "who" to "<red>Mallory") }
        val name = requireNotNull(spec.name)
        assertEquals("Guard <red>Mallory", plain.serialize(name.render(Text.DEFAULT)))
        assertTrue(spec.nameVisible)
    }

    @Test
    fun `a name can be shown only when looked at`() {
        assertFalse(entity<Zombie> { name("Guard", visible = false) }.nameVisible)
    }

    @Test
    fun `a blank name or a value key that is not a tag name is a programming error`() {
        assertThrows<IllegalArgumentException> { entity<Zombie> { name(" ") } }
        assertThrows<IllegalArgumentException> { entity<Zombie> { name("Hi <Who>", "Who" to "x") } }
    }

    @Test
    fun `living settings and mob settings are recorded in order`() {
        val sword = item(Material.IRON_SWORD)
        val spec = entity<Zombie> {
            ai = false
            attribute(AttributeKey.MAX_HEALTH, 40.0)
            attribute(AttributeKey.SCALE, 1.5)
            equip(EquipmentSlot.HAND, sword, dropChance = 0f)
            equip(EquipmentSlot.HEAD, item(Material.IRON_HELMET))
            removeGoals(GoalType.MOVE, GoalType.TARGET)
            goal(2, wander)
        }
        assertFalse(spec.ai)
        assertEquals(listOf(AttributeKey.MAX_HEALTH, AttributeKey.SCALE), spec.attributes.keys.toList())
        assertEquals(40.0, spec.attributes[AttributeKey.MAX_HEALTH])
        assertEquals(EquipmentItem(sword, 0f), spec.equipment[EquipmentSlot.HAND])
        assertNull(spec.equipment[EquipmentSlot.HEAD]?.dropChance)
        assertEquals(setOf(GoalType.MOVE, GoalType.TARGET), spec.removedGoals)
        assertEquals(listOf(2), spec.goals.map { it.priority })
        assertSame(wander, spec.goals.single().goal)
    }

    @Test
    fun `a goal with the same key replaces the earlier one and data keeps the last value per key`() {
        val again = mobGoal<Mob>(NamespacedKey("test", "wander"), GoalType.LOOK) {}
        val spec = entity<Zombie> {
            goal(1, wander)
            goal(5, again)
            data(owner, "first")
            data(owner, "second")
        }
        assertEquals(1, spec.goals.size)
        assertSame(again, spec.goals.single().goal)
        assertEquals(5, spec.goals.single().priority)
        assertEquals("second", spec.data.single().value)
    }

    @Test
    fun `out-of-range values are programming errors`() {
        assertThrows<IllegalArgumentException> { entity<Zombie> { attribute(AttributeKey.ARMOR, Double.NaN) } }
        assertThrows<IllegalArgumentException> { entity<Zombie> { equip(EquipmentSlot.HAND, item(Material.STICK), dropChance = 1.5f) } }
        assertThrows<IllegalArgumentException> { entity<Zombie> { goal(-1, wander) } }
    }

    @Test
    fun `a derived spec changes only what it names and leaves the original alone`() {
        val base = entity<Zombie> {
            name("Guard")
            persistent = true
            attribute(AttributeKey.ARMOR, 4.0)
            goal(1, wander)
        }
        val glowing = base.with {
            glowing = true
            attribute(AttributeKey.ARMOR, 8.0)
        }
        assertTrue(glowing.glowing)
        assertTrue(glowing.persistent)
        assertEquals("Guard", glowing.name?.template)
        assertEquals(8.0, glowing.attributes[AttributeKey.ARMOR])
        assertEquals(1, glowing.goals.size)
        assertFalse(base.glowing)
        assertEquals(4.0, base.attributes[AttributeKey.ARMOR])
    }

    @Test
    fun `a goal needs at least one kind of control`() {
        assertThrows<IllegalArgumentException> { mobGoal<Zombie>(NamespacedKey("test", "nothing")) {} }
    }

    @Test
    fun `a goal keeps its key, its mob type and its kinds of control`() {
        val goal = mobGoal<Zombie>(NamespacedKey("test", "guard"), GoalType.MOVE, GoalType.LOOK) { activateWhen { true } }
        assertEquals(NamespacedKey("test", "guard"), goal.key)
        assertSame(Zombie::class.java, goal.type)
        assertEquals(setOf(GoalType.MOVE, GoalType.LOOK), goal.types)
    }
}
