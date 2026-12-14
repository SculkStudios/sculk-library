@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package docs.pages.guides_countdowns

import docs.given.unreachable
import org.bukkit.Location
import org.bukkit.entity.Player
import studio.sculk.execution.SculkScope

/** Where /spawn leads. */
val spawnPoint: Location get() = unreachable()

/** The name of the home being teleported to. */
val homeName: String get() = unreachable()

/** A test's player. */
val steve: Player get() = unreachable()

/** A minigame arena: who is in it, the scope of its current game, and how a game starts. */
class Arena(val players: List<Player>, val scope: SculkScope) {
    fun begin(): Unit = unreachable()
}

val arena: Arena get() = unreachable()
