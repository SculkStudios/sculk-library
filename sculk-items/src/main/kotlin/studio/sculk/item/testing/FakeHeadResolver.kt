@file:OptIn(SculkExperimental::class)

package studio.sculk.item.testing

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.HeadResolver
import studio.sculk.item.Profile
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A [HeadResolver] for tests that never touches the network. It knows the [players] it was given, by
 * name (any case) or UUID, and answers any other name or UUID with the failure a real resolver gives
 * for a player Mojang does not know. A profile that has a texture comes back unchanged. Thread-safe.
 */
@SculkExperimental
public class FakeHeadResolver(players: Collection<Profile> = emptyList()) : HeadResolver {
    private val known = players.filter { it.texture != null }

    /** Every profile [resolve] was asked for, in order. */
    public val asked: List<Profile> get() = requests.toList()
    private val requests = CopyOnWriteArrayList<Profile>()

    override suspend fun resolve(profile: Profile): SculkResult<Profile> {
        requests += profile
        if (profile.texture != null) return SculkResult.success(profile)
        val match = known.firstOrNull { player ->
            (profile.uuid != null && player.uuid == profile.uuid) ||
                (profile.name != null && player.name?.lowercase(Locale.ROOT) == profile.name.lowercase(Locale.ROOT))
        }
        return match?.let { SculkResult.success(it) }
            ?: SculkFailure.InvalidInput("head", "a player Mojang knows", "'${profile.name ?: profile.uuid}'")
    }
}
