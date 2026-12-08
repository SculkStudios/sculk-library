package docs.pages.guides_caching

import docs.given.unreachable
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.Secret
import studio.sculk.cache.Cache
import studio.sculk.cache.CacheLookup
import studio.sculk.cache.CacheSettings
import studio.sculk.cache.LoadingCache
import studio.sculk.data.Field
import studio.sculk.data.Repository
import studio.sculk.execution.SculkScope
import studio.sculk.getOrElse
import studio.sculk.map
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import java.util.UUID
import kotlin.time.Duration.Companion.minutes

/** The value the examples cache: a player's profile, stored in a repository. */
@Serializable
data class Profile(@Contextual val uuid: UUID, val name: String)

/** The profile repository from the databases guide, and its `uuid` column. */
val repository: Repository<Profile, UUID> get() = unreachable()
val uuid: Field<UUID> get() = unreachable()

/** The cache from "Make a cache", bound to its loader. */
val profiles: LoadingCache<UUID, Profile> get() = unreachable()

/** The settings from "Make a cache". */
val settings: CacheSettings get() = unreachable()

/** A profile just saved, and the players a moderator kicked. */
val updated: Profile get() = unreachable()
val kickedPlayers: Set<UUID> get() = unreachable()

/** A cached price, for the Caffeine example. */
class Price(val coins: Long)

/** Secrets from the plugin's configuration. */
val valkeyPassword: Secret get() = unreachable()
val cacheSecret: Secret get() = unreachable()

/** The key and value the test stores. */
val id: UUID get() = unreachable()
val profile: Profile get() = unreachable()
