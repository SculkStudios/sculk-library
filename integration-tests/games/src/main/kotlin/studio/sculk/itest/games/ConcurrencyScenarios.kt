@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.games

import org.bukkit.Bukkit
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.withAsync
import studio.sculk.game.Game
import studio.sculk.game.gameSpec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

internal const val CROSS = "games-asking-each-other-from-two-threads-both-go-on-and-the-server-ticks"
internal const val ORDER = "what-a-game-asks-of-another-reaches-it-in-the-order-it-was-asked"

private const val PAIRS = 20
private const val ROUNDS = 40
private const val TICKS_TO_SEE = 40
private const val HOLD_SECONDS = 20L
private val LONGEST_STALL_NANOS = TimeUnit.SECONDS.toNanos(5)

/**
 * Each game's handler asks the other to go to its next round, and the two are started from two threads at once, so
 * every request arrives while the other game is changing on another thread. Both games must enter every round, and the
 * server must keep ticking. One thread's even rounds and the other's odd ones may interleave in any way.
 */
internal suspend fun Suite.gamesAskingEachOther() {
    val peers = ConcurrentHashMap<Game<*>, Game<Phase>>()
    val entered = ConcurrentHashMap<Game<*>, CopyOnWriteArrayList<Int>>()
    var completed = 0
    val spec = gameSpec<Phase>("ping", Phase.Lobby) {
        // Nobody plays: a game with no players in a state that takes no joins would end on entering its first round.
        endWhenEmpty = false
        state<Phase.Round> {
            onEnter {
                entered.computeIfAbsent(game) { CopyOnWriteArrayList() }.add(state.n)
                if (state.n < ROUNDS) peers[game]?.transition(Phase.Round(state.n + 1))
            }
        }
    }
    verdict(CROSS) {
        val found = Findings()
        val ticks = AtomicLong()
        val longestGap = AtomicLong()
        val last = AtomicLong(System.nanoTime())
        val heartbeat = Bukkit.getGlobalRegionScheduler().runAtFixedRate(sculk.plugin, { _ ->
            val now = System.nanoTime()
            longestGap.accumulateAndGet(now - last.getAndSet(now), ::maxOf)
            ticks.incrementAndGet()
        }, 1, 1)
        try {
            for (pair in 1..PAIRS) {
                val a = games.start(spec)
                val b = games.start(spec)
                peers[a] = b
                peers[b] = a
                val gate = CyclicBarrier(2)
                listOf(a, b).forEach { game ->
                    thread(isDaemon = true, name = "games-ask-${game.name}") {
                        gate.await()
                        game.transition(Phase.Round(0))
                    }
                }
                try {
                    until("pair $pair to enter all ${ROUNDS + 1} rounds", 20) {
                        listOf(a, b).all { (entered[it]?.size ?: 0) >= ROUNDS + 1 }
                    }
                } catch (stalled: IllegalStateException) {
                    found.expect(false, "pair $pair entered every round") {
                        "${a.state} and ${b.state}, rounds entered ${entered[a]?.size} and ${entered[b]?.size}"
                    }
                    break
                }
                completed++
                a.end()
                b.end()
                found.expect(a.isEnded && b.isEnded, "pair $pair ended") { "${a.isEnded} and ${b.isEnded}" }
            }
            val before = ticks.get()
            until("the server to tick $TICKS_TO_SEE more times", 20) { ticks.get() - before >= TICKS_TO_SEE }
            found.expect(longestGap.get() < LONGEST_STALL_NANOS, "no tick waited longer than 5 seconds") {
                "${TimeUnit.NANOSECONDS.toMillis(longestGap.get())} ms"
            }
            found.note("$completed of $PAIRS pairs of games entered $ROUNDS rounds each; longest tick ${TimeUnit.NANOSECONDS.toMillis(longestGap.get())} ms")
        } finally {
            heartbeat.cancel()
            games.running.filter { it.spec.id == "ping" }.forEach { it.end() }
        }
        found.verdict()
    }
}

/**
 * One game's handler asks another for every round in turn. The first half is asked while that game is held by a handler on
 * another thread, the second half once it may be free again: none of those may overtake what still waits.
 */
internal suspend fun Suite.askedInOrder() = verdict(ORDER) {
    val held = CountDownLatch(1)
    val release = CountDownLatch(1)
    val entered = CopyOnWriteArrayList<Int>()
    val asked = games.start(
        gameSpec<Phase>("asked", Phase.Lobby) {
            endWhenEmpty = false
            state(Phase.Playing) {
                onEnter {
                    held.countDown()
                    release.await(HOLD_SECONDS, TimeUnit.SECONDS)
                }
            }
            state<Phase.Round> { onEnter { entered += state.n } }
        },
    )
    val asking = games.start(
        gameSpec<Phase>("asking", Phase.Lobby) {
            endWhenEmpty = false
            state(Phase.Playing) {
                onEnter {
                    for (round in 1..ROUNDS) {
                        if (round == ROUNDS / 2) release.countDown()
                        asked.transition(Phase.Round(round))
                    }
                }
            }
        },
    )
    try {
        thread(isDaemon = true, name = "games-hold") { asked.transition(Phase.Playing) }
        withAsync { check(held.await(HOLD_SECONDS, TimeUnit.SECONDS)) { "the asked game never entered its first state" } }
        thread(isDaemon = true, name = "games-ask") { asking.transition(Phase.Playing) }
        until("the asked game to enter its last round", 20) { asked.state == Phase.Round(ROUNDS) }
        val rounds = entered.toList()
        (rounds == (1..ROUNDS).toList()) to "$ROUNDS rounds asked of a busy game were entered as $rounds"
    } finally {
        release.countDown()
        asking.end()
        asked.end()
    }
}
