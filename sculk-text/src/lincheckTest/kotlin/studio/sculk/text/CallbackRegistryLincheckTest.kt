@file:OptIn(SculkExperimental::class)

package studio.sculk.text

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.event.ClickEvent
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.ResourceScope
import studio.sculk.annotation.SculkExperimental
import studio.sculk.lincheck.checkInterleavings
import studio.sculk.lincheck.checkModel
import studio.sculk.lincheck.checkStress
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@Param(name = "click", gen = IntGen::class, conf = "0:1")
class CallbackRegistryLincheckTest {
    private val scope = ResourceScope.root("plugin")
    private val registry = CallbackRegistry({ 0L }) { id, _ -> ClickEvent.runCommand("/callback $id") }

    // Click 0 has two uses, click 1 one.
    private val clicks = List(2) { index -> registry.create(scope, CallbackOptions(uses = 2 - index)) {} }

    /**
     * Whether a press as a client sends it ran the callback, run inline where Paper hands it to the player's thread. Only
     * that is compared: a press racing the last use or a close is refused as [ClickOutcome.USED_UP] where one run after it
     * would read [ClickOutcome.UNKNOWN], and both refusals run nothing.
     */
    @Operation
    fun press(@Param(name = "click") click: Int): Boolean =
        registry.press(id(clicks[click]), PLAYER, Audience.empty(), { true }) { run -> run() } == ClickOutcome.RAN

    @Operation
    fun close(@Param(name = "click") click: Int) = clicks[click].close()

    @Operation
    fun remaining(@Param(name = "click") click: Int): Int = clicks[click].remainingUses

    @Operation
    fun closeScope() = scope.close()

    @Test
    fun `presses and closes from many threads behave as some order of them run one at a time`() = checkModel(this::class)

    @Test
    fun `presses and closes under real thread contention behave as some order of them run one at a time`() = checkStress(this::class)

    @Test
    fun `racing presses run a callback no more often than its uses allow`() = checkInterleavings {
        val registry = CallbackRegistry({ 0L }) { id, _ -> ClickEvent.runCommand("/callback $id") }
        val runs = AtomicInteger()
        val click = registry.create(ResourceScope.root("plugin"), CallbackOptions(uses = 2)) { runs.incrementAndGet() }
        val pressers = List(3) { thread { registry.press(id(click), PLAYER, Audience.empty(), { true }) { run -> run() } } }
        pressers.forEach(Thread::join)
        assertEquals(2, runs.get())
        assertEquals(0, registry.size)
    }

    @Test
    fun `a press racing the scope's close runs the callback at most once and leaves nothing registered`() = checkInterleavings {
        val registry = CallbackRegistry({ 0L }) { id, _ -> ClickEvent.runCommand("/callback $id") }
        val scope = ResourceScope.root("plugin")
        val runs = AtomicInteger()
        val click = registry.create(scope, CallbackOptions(uses = 5)) { runs.incrementAndGet() }
        val presser = thread { registry.press(id(click), PLAYER, Audience.empty(), { true }) { run -> run() } }
        val closer = thread { scope.close() }
        presser.join()
        closer.join()
        assertTrue(runs.get() <= 1)
        assertEquals(0, registry.size)
        assertEquals(0, click.remainingUses)
    }

    private companion object {
        val PLAYER: UUID = UUID(0, 1)

        fun id(click: CallbackClick): String = click.action.value
    }
}
