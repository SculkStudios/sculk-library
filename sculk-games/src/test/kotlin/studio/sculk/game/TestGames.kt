package studio.sculk.game

import studio.sculk.SculkResult
import studio.sculk.failureOrNull

/** The phases most tests play through. */
sealed interface Phase {
    data object Lobby : Phase

    data object Countdown : Phase

    data object Playing : Phase

    data class Ending(val winner: String?) : Phase
}

/** The refusal reason of a failed result, or null for a success. */
fun SculkResult<*>.refusal(): GameRefused.Reason? = (failureOrNull() as? GameRefused)?.reason

/** A plain game of [min] to [max] players whose states do nothing unless [configure] says so. */
fun plainGame(min: Int = 1, max: Int = 8, configure: GameSpecBuilder<Phase>.() -> Unit = {}): GameSpec<Phase> =
    gameSpec<Phase>("test", Phase.Lobby) {
        players(min, max)
        configure()
    }
