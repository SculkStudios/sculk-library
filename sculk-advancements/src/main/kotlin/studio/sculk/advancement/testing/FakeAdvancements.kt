package studio.sculk.advancement.testing

import net.kyori.adventure.key.Key
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.advancement.AdvancementSpec
import studio.sculk.advancement.Advancements
import studio.sculk.annotation.SculkExperimental
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * An [Advancements] for tests, without a server. It knows the advancements of [specs] only and
 * refuses any other key as the server refuses one it has not loaded; every player in [online] is
 * online, and refused otherwise. It models completion, not criteria: one grant completes one.
 */
@SculkExperimental
public class FakeAdvancements(specs: List<AdvancementSpec>, online: Set<UUID>) : Advancements {
    private val known: Set<Key> = specs.mapTo(HashSet()) { it.key }
    private val online: MutableSet<UUID> = ConcurrentHashMap.newKeySet<UUID>().apply { addAll(online) }
    private val done: MutableSet<Pair<UUID, Key>> = ConcurrentHashMap.newKeySet()

    /** Every grant that is currently in effect, as player and advancement. */
    public val granted: Set<Pair<UUID, Key>> get() = done.toSet()

    /** Brings [player] online, or takes it offline. */
    public fun setOnline(player: UUID, isOnline: Boolean) {
        if (isOnline) online += player else online -= player
    }

    override fun grant(player: UUID, key: Key): SculkResult<Boolean> = checked(player, key) { done.add(player to key) }

    override fun revoke(player: UUID, key: Key): SculkResult<Boolean> = checked(player, key) { done.remove(player to key) }

    override fun isDone(player: UUID, key: Key): SculkResult<Boolean> = checked(player, key) { (player to key) in done }

    private fun checked(player: UUID, key: Key, action: () -> Boolean): SculkResult<Boolean> {
        if (player !in online) return SculkFailure.InvalidInput("player", "an online player", player.toString())
        if (key !in known) return SculkFailure.InvalidInput("advancement", "a loaded advancement", key.asString())
        return SculkResult.success(action())
    }
}
