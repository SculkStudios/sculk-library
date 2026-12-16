package studio.sculk.effect

import org.bukkit.NamespacedKey
import org.bukkit.attribute.AttributeModifier
import org.bukkit.attribute.AttributeModifier.Operation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import studio.sculk.annotation.SculkInternal

/** A waypoint's range comes to what was asked for, over what Minecraft computes: (base + added) x (1 + scalars) x each factor. */
@OptIn(SculkInternal::class)
class WaypointRangesTest {
    private val modifiers = LinkedHashMap<String, AttributeModifier>()

    private fun put(name: String, amount: Double, operation: Operation) {
        modifiers[name] = AttributeModifier(NamespacedKey("test", name), amount, operation)
    }

    private fun show(base: Double, range: Double) {
        modifiers -= "show"
        put("show", WaypointRanges.amountFor(range, base, modifiers.values), Operation.ADD_NUMBER)
    }

    private fun value(base: Double): Double {
        fun amounts(operation: Operation) = modifiers.values.filter { it.operation == operation }.map { it.amount }
        val added = base + amounts(Operation.ADD_NUMBER).sum()
        return amounts(Operation.MULTIPLY_SCALAR_1).fold(added * (1 + amounts(Operation.ADD_SCALAR).sum())) { all, it -> all * (1 + it) }
    }

    @ParameterizedTest
    @ValueSource(doubles = [0.0, 6.0E7])
    fun `a shown range is the range asked for, whatever the entity's own, and closing gives that back`(base: Double) {
        show(base, 32.0)
        assertEquals(32.0, value(base))
        show(base, 64.0)
        assertEquals(64.0, value(base))
        put("hide", -1.0, Operation.MULTIPLY_SCALAR_1)
        assertEquals(0.0, value(base))
        show(base, 16.0)
        assertEquals(0.0, value(base), "hiding wins over showing")
        modifiers -= "hide"
        assertEquals(16.0, value(base))
        modifiers -= "show"
        assertEquals(base, value(base))
    }

    @ParameterizedTest
    @ValueSource(doubles = [0.0, 6.0E7])
    fun `another plugin's modifiers are counted in`(base: Double) {
        put("added", 100.0, Operation.ADD_NUMBER)
        put("scaled", 0.5, Operation.ADD_SCALAR)
        put("doubled", 1.0, Operation.MULTIPLY_SCALAR_1)
        show(base, 32.0)
        assertEquals(32.0, value(base), 1e-6)
    }
}
