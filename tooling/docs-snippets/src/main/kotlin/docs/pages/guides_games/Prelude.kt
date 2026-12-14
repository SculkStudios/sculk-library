package docs.pages.guides_games

import docs.given.unreachable
import studio.sculk.game.GameSpec

// The game the page builds in its first example, for the examples that use it.
sealed interface Phase {
    data object Lobby : Phase

    data object Fighting : Phase

    data class Over(val winner: String?) : Phase
}

val lastOneStanding: GameSpec<Phase> get() = unreachable()
