@file:OptIn(studio.sculk.annotation.SculkExperimental::class)

package studio.sculk.dialog

import net.kyori.adventure.key.Key
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.lincheck.checkInterleavings
import studio.sculk.lincheck.checkModel
import studio.sculk.task.Answer
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.concurrent.thread

@Param(name = "player", gen = IntGen::class, conf = "0:1")
@Param(name = "showing", gen = IntGen::class, conf = "0:1")
class DialogShowingsLincheckTest {
    // Each scenario gets a new test instance, and with it showings of its own.
    private val registry = DialogShowings()

    private val showings = AtomicReferenceArray<DialogShowings.Showing>(PLAYERS * SHOWINGS)

    @Operation
    fun show(@Param(name = "player") player: Int, @Param(name = "showing") showing: Int) {
        showings.set(player * SHOWINGS + showing, registry.begin(players[player], setOf(DIALOG)))
    }

    // The decision a press makes; that the handler then runs once is checked by the thread tests below.
    @Operation
    fun answer(@Param(name = "player") player: Int, @Param(name = "showing") showing: Int): Boolean =
        showings.get(player * SHOWINGS + showing)?.let { registry.answer(it, PRESS) } ?: false

    // answerRegistered is left out: a registered press that races a newer showing answers neither, which no order of the two
    // explains, and is the safe outcome, since the press was made on the dialog the newer showing replaced.

    @Operation
    fun forget(@Param(name = "player") player: Int) = registry.forget(players[player], Answer.Reason.CLOSED)

    @AfterEach
    fun forgetEveryShowing() = registry.clear()

    @Test
    fun `answers, showings and closes from many threads behave as some order of them run one at a time`() = checkModel(this::class)

    @Test
    fun `a showing's handler runs once however many presses of it race`() = checkInterleavings {
        registry.clear()
        val ran = AtomicInteger()
        val shown = registry.begin(players[0])
        shown.onAnswer = { ran.incrementAndGet() }
        val presses = List(3) { button -> thread { registry.press(shown, DialogPress(null, button, emptyMap())) } }
        presses.forEach(Thread::join)
        assertEquals(1, ran.get())
    }

    @Test
    fun `a press racing a newer showing either answers the old one or nothing, never the new one`() = checkInterleavings {
        registry.clear()
        val oldRan = AtomicInteger()
        val newRan = AtomicInteger()
        val old = registry.begin(players[0])
        old.onAnswer = { oldRan.incrementAndGet() }
        val presser = thread { registry.press(old, DialogPress(null, 0, emptyMap())) }
        val shower = thread { registry.begin(players[0]).onAnswer = { newRan.incrementAndGet() } }
        presser.join()
        shower.join()
        assertTrue(oldRan.get() <= 1)
        assertEquals(0, newRan.get())
    }

    private companion object {
        const val PLAYERS = 2
        const val SHOWINGS = 2
        val players = List(PLAYERS) { UUID(0, it.toLong()) }
        val DIALOG: Key = Key.key("test", "form")
        val PRESS = DialogPress(null, 0, emptyMap())
    }
}
