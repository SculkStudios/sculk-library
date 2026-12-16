package studio.sculk.game

import java.util.concurrent.locks.ReentrantLock

/**
 * What one thread does between taking a game's lock and holding none again. Inside it the thread waits for
 * no other game: [enter] refuses one that is busy, and [afterwards] keeps work until every game is free.
 */
internal class GameTurn private constructor() {
    private class Waiting(val game: ReentrantLock?, val action: () -> Unit)

    private val waiting = ArrayDeque<Waiting>()
    private var held = 0
    private var finishing = false

    // Every action runs even when one fails, as each belongs to another game or caller.
    private fun finish() {
        finishing = true
        var failed: Throwable? = null
        while (true) {
            val next = waiting.removeFirstOrNull() ?: break
            try {
                next.action()
            } catch (failure: Throwable) {
                val first = failed
                if (first == null) {
                    failed = failure
                } else if (first !== failure) {
                    first.addSuppressed(failure)
                }
            }
        }
        turns.remove()
        failed?.let { throw it }
    }

    companion object {
        // Removed as each turn ends, so a server thread keeps nothing of a plugin that was disabled.
        private val turns = ThreadLocal<GameTurn>()

        /** Whether this thread holds the lock of any game. */
        val isInGame: Boolean get() = (turns.get()?.held ?: 0) > 0

        /** Takes the lock [game], waiting for it unless this thread is inside another game: then false when it is taken. */
        fun enter(game: ReentrantLock): Boolean {
            val turn = turns.get() ?: GameTurn()
            if (turn.held == 0) {
                game.lock()
            } else if (!game.tryLock()) {
                return false
            }
            if (turn.held++ == 0) turns.set(turn)
            return true
        }

        /** Gives back what [enter] took, and then runs what waited when this thread holds no game any more. */
        fun exit(game: ReentrantLock) {
            val turn = checkNotNull(turns.get()) { "A game was left by a thread that never entered it." }
            game.unlock()
            if (--turn.held == 0 && !turn.finishing) turn.finish()
        }

        /** Runs [action] once this thread holds no game, at once when it already holds none. [game] names the one it is for. */
        fun afterwards(game: ReentrantLock? = null, action: () -> Unit) {
            val turn = turns.get()?.takeIf { it.held > 0 } ?: return action()
            turn.waiting.addLast(Waiting(game, action))
        }

        /** Whether this thread is inside a game and something for [game] waits, so that what is asked of it next waits behind that. */
        fun isWaitingFor(game: ReentrantLock): Boolean = isInGame && turns.get()?.waiting?.any { it.game === game } == true
    }
}
