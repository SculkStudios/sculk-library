package studio.sculk.game

import studio.sculk.SculkHandle
import studio.sculk.event.EventPriority
import studio.sculk.event.SculkEvents
import kotlin.reflect.KClass

/**
 * [platform]'s events for the state [game] entered as [generation], or for the whole game when null. Listeners run as
 * handlers of the game, see [Game.runListener]; observers suspend, so no lock is held for them and they end with
 * the scope alone.
 */
internal class GameEvents(private val platform: SculkEvents, private val game: Game<*>, private val generation: Long?) :
    SculkEvents by platform {
    override fun <E : Any> listen(type: KClass<E>, priority: EventPriority, includeCancelled: Boolean, handler: (E) -> Unit): SculkHandle =
        platform.listen(type, priority, includeCancelled) { event -> game.runListener(generation) { handler(event) } }

    override fun toString(): String = "GameEvents(${game.name}, $platform)"
}
