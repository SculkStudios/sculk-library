package studio.sculk.text

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.event.ClickEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.ResourceScope
import studio.sculk.annotation.SculkExperimental
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(SculkExperimental::class)
class CallbackRegistryTest {
    private var now = 0L
    private val registry = CallbackRegistry({ now }) { id, _ -> ClickEvent.runCommand("/cb $id") }
    private val scope = ResourceScope.root("test")
    private val alex = UUID(0, 1)
    private val sam = UUID(0, 2)
    private val ran = mutableListOf<Pair<UUID, Int>>()

    private fun press(click: CallbackClick, player: UUID, permissions: Set<String> = emptySet()): ClickOutcome =
        registry.press(click.action.value, player, Audience.empty(), permissions::contains) { it() }

    private fun create(options: CallbackOptions = CallbackOptions()): CallbackClick =
        registry.create(scope, options) { context -> ran += context.player to context.use }

    @Test
    fun `a single use callback runs once and refuses the second press`() {
        val click = create()
        assertEquals(TextAction.Kind.CALLBACK, click.action.kind)
        assertEquals(ClickOutcome.RAN, press(click, alex))
        assertEquals(ClickOutcome.UNKNOWN, press(click, alex))
        assertEquals(listOf(alex to 1), ran)
        assertFalse(click.isActive)
    }

    @Test
    fun `a click for one player refuses everyone else without spending a use`() {
        val click = create(CallbackOptions(uses = 1, player = alex))
        assertEquals(ClickOutcome.WRONG_PLAYER, press(click, sam))
        assertEquals(ClickOutcome.RAN, press(click, alex))
        assertEquals(listOf(alex to 1), ran)
    }

    @Test
    fun `permission is checked when the click is pressed`() {
        val click = create(CallbackOptions(uses = 2, permission = "shop.buy"))
        assertEquals(ClickOutcome.NO_PERMISSION, press(click, alex))
        assertEquals(2, click.remainingUses)
        assertEquals(ClickOutcome.RAN, press(click, alex, setOf("shop.buy")))
    }

    @Test
    fun `an n use callback counts presses across players`() {
        val click = create(CallbackOptions(uses = 3))
        repeat(3) { assertEquals(ClickOutcome.RAN, press(click, if (it % 2 == 0) alex else sam)) }
        assertEquals(ClickOutcome.UNKNOWN, press(click, alex))
        assertEquals(listOf(1, 2, 3), ran.map { it.second })
    }

    @Test
    fun `an expired callback runs nothing`() {
        val click = create(CallbackOptions(lifetime = 10.seconds))
        now += 11.seconds.inWholeNanoseconds
        assertEquals(ClickOutcome.EXPIRED, press(click, alex))
        assertTrue(ran.isEmpty())
    }

    @Test
    fun `closing the owning scope ends every callback it owns`() {
        val child = scope.child("menu")
        val click = registry.create(child, CallbackOptions(uses = 5)) { ran += it.player to it.use }
        child.close()
        assertEquals(ClickOutcome.UNKNOWN, press(click, alex))
        assertEquals(0, registry.size)
    }

    @Test
    fun `closing a callback releases it from its scope`() {
        val click = create()
        click.close()
        assertEquals(ClickOutcome.UNKNOWN, press(click, alex))
        scope.close()
        assertEquals(0, registry.size)
    }

    @Test
    fun `a forged id is unknown`() {
        create()
        assertEquals(ClickOutcome.UNKNOWN, registry.press("0123456789abcdef0123456789abcdef", alex, Audience.empty(), { true }) { it() })
    }

    @Test
    fun `callback options refuse zero uses, no lifetime and a lifetime past an hour`() {
        assertThrows<IllegalArgumentException> { CallbackOptions(uses = 0) }
        assertThrows<IllegalArgumentException> { CallbackOptions(lifetime = 0.seconds) }
        assertThrows<IllegalArgumentException> { CallbackOptions(lifetime = 61.minutes) }
    }
}
