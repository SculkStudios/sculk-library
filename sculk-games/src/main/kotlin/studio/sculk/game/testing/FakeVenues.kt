package studio.sculk.game.testing

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.delayTicks
import studio.sculk.game.GameVenue
import studio.sculk.game.GameVenues
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * [GameVenues] for tests of pools: hands out named venues, `venue-1`, `venue-2` and so on, after
 * [prepareTicks] of game time each, as copying a world would take, up to [capacity] at once. It
 * models no world; set [refusal] to make every acquire fail with it, as a server that cannot create
 * worlds does. Thread-safe.
 */
@SculkExperimental
public class FakeVenues(override val capacity: Int = Int.MAX_VALUE, private val prepareTicks: Int = 0) : GameVenues {
    /** A venue this fake handed out. */
    @SculkExperimental
    public data class FakeVenue(override val name: String) : GameVenue

    private val counter = AtomicInteger()
    private val handedOut = CopyOnWriteArrayList<FakeVenue>()
    private val takenBack = CopyOnWriteArrayList<FakeVenue>()

    /** When set, every acquire fails with it. */
    @Volatile
    public var refusal: SculkFailure? = null

    /** Every venue handed out, in order. */
    public val acquired: List<GameVenue> get() = handedOut.toList()

    /** Every venue given back, in order. */
    public val released: List<GameVenue> get() = takenBack.toList()

    /** How many venues are out now. */
    public val inUse: Int get() = handedOut.size - takenBack.size

    override suspend fun acquire(): SculkResult<GameVenue> {
        refusal?.let { return it }
        if (prepareTicks > 0) delayTicks(prepareTicks)
        check(inUse < capacity) { "A pool asked for more than the $capacity venues it was told exist." }
        val venue = FakeVenue("venue-${counter.incrementAndGet()}")
        handedOut += venue
        return SculkResult.success(venue)
    }

    override suspend fun release(venue: GameVenue) {
        check(venue is FakeVenue && venue in handedOut && venue !in takenBack) {
            "$venue was not handed out by this fake, or was given back twice."
        }
        takenBack += venue
    }
}
