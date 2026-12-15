package studio.sculk.profile

import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.cache.Cache
import studio.sculk.cache.CacheSettings
import studio.sculk.execution.SculkScope
import studio.sculk.time.SculkClock
import java.util.Locale
import java.util.UUID
import kotlin.time.Duration

/**
 * Minecraft accounts by name or UUID: asked of the [ProfileIndex] first, then of Mojang, with answers
 * cached under [ProfileSettings].
 *
 * Every lookup suspends without blocking a thread, so it may be called from a tick thread inside a
 * coroutine; it never touches the world. Concurrent lookups of one name or UUID share a single request.
 * A name that cannot be a Minecraft name (1 to 16 letters, digits or `_`) has no account and never
 * reaches the network. A lookup that cannot finish fails with [ProfileLookupFailed], saying what Mojang
 * answered, or [SculkFailure.Timeout]; a failure is never cached. Owned by the scope it was opened in:
 * after it closes, every lookup fails with [SculkFailure.Closed]. Thread-safe.
 *
 * A [MojangProfile]'s [SkinTextures] are the value and signature a player head or an NPC skin takes.
 */
@SculkExperimental
public interface Profiles : SculkHandle {
    /** The UUID of the account named [name], ignoring case; null when no account has that name. */
    public suspend fun findId(name: String): SculkResult<UUID?>

    /**
     * The UUIDs of the accounts named [names], keyed by the names as given; a name no account has is left
     * out. Names Mojang is asked about go ten to a request. The first failure fails the whole lookup.
     */
    public suspend fun findIds(names: Collection<String>): SculkResult<Map<String, UUID>>

    /** The current name of the account [id]; null when there is no such account. */
    public suspend fun findName(id: UUID): SculkResult<String?>

    /** The account [id] with its signed [SkinTextures]; null when there is no such account. */
    public suspend fun findProfile(id: UUID): SculkResult<MojangProfile?>

    /** The account named [name], ignoring case, with its signed [SkinTextures]; null when no account has that name. */
    public suspend fun findProfile(name: String): SculkResult<MojangProfile?>

    @SculkExperimental
    public companion object {
        /**
         * Lookups owned by [scope], asking [index] before Mojang. [clock] times the cache and the
         * rate-limit backoff. Throws [IllegalStateException] when [scope] is already closed.
         */
        public fun open(
            scope: SculkScope,
            settings: ProfileSettings = ProfileSettings(),
            index: ProfileIndex = ProfileIndex.NONE,
            clock: SculkClock = SculkClock.SYSTEM,
        ): Profiles {
            check(!scope.isClosed) { "Scope '${scope.name}' is closed; profiles opened in it would never close." }
            return CachedProfiles(scope, settings, index, MojangApi(settings, clock), clock)
        }

        /**
         * The UUID an offline-mode server gives the player named [name]: the name-based (version 3) UUID of
         * `OfflinePlayer:<name>` in UTF-8, as the vanilla server computes it. Case counts, so `Steve` and
         * `steve` are two players. Never asks Mojang.
         */
        public fun offlineId(name: String): UUID = UUID.nameUUIDFromBytes("$OFFLINE_PREFIX$name".toByteArray(Charsets.UTF_8))

        /**
         * Whether [id] is name-based (version 3), as every [offlineId] is, rather than the random (version 4)
         * UUID of a premium account. It cannot tell whose name [id] came from.
         */
        public fun isOfflineId(id: UUID): Boolean = id.version() == NAME_BASED_VERSION

        private const val OFFLINE_PREFIX = "OfflinePlayer:"
        private const val NAME_BASED_VERSION = 3

        private val NAME = Regex("[A-Za-z0-9_]{1,16}")

        /** Whether [name] can be a Minecraft account's name. */
        internal fun isName(name: String): Boolean = NAME.matches(name)
    }
}

/**
 * A lookup Mojang could not answer: it failed with [reason], an HTTP status or an unreadable answer.
 * [retryAfter] is set when Mojang is limiting this server's requests, and says when to ask again.
 */
@SculkExperimental
public class ProfileLookupFailed(
    /** What was looked up: `the name Notch`. */
    public val lookup: String,
    public val reason: String,
    public val retryAfter: Duration? = null,
) : SculkFailure() {
    override val message: String get() = "Could not look up $lookup at Mojang: $reason."

    override val hint: String?
        get() = retryAfter?.let { "Mojang limits how often a server may ask; try again in $it, or raise ProfileSettings.cacheFor." }
}

internal class CachedProfiles(
    scope: SculkScope,
    settings: ProfileSettings,
    private val index: ProfileIndex,
    private val api: MojangApi,
    clock: SculkClock,
) : Profiles {
    private val cacheSettings =
        CacheSettings(maximumSize = settings.maximumSize, expireAfterWrite = settings.cacheFor, absentFor = settings.absentFor)
    private val ids: Cache<String, UUID> = Cache.open(scope, cacheSettings, clock)
    private val profiles: Cache<UUID, MojangProfile> = Cache.open(scope, cacheSettings, clock)

    override suspend fun findId(name: String): SculkResult<UUID?> {
        if (!Profiles.isName(name)) return SculkResult.success(null)
        index.findId(name)?.let { return SculkResult.success(it) }
        return ids.get(name.lowercase(Locale.ROOT)) { key -> api.id(key) }
    }

    override suspend fun findIds(names: Collection<String>): SculkResult<Map<String, UUID>> {
        val valid = names.filter(Profiles::isName)
        val found = LinkedHashMap<String, UUID>()
        val remaining = mutableListOf<String>()
        for (name in valid) {
            val known = index.findId(name)
            if (known != null) found[name] = known else remaining += name
        }
        if (remaining.isNotEmpty()) {
            val keys = remaining.mapTo(LinkedHashSet()) { it.lowercase(Locale.ROOT) }
            val loaded = when (val result = ids.getAll(keys) { asked -> api.ids(asked) }) {
                is SculkResult.Success -> result.value
                is SculkFailure -> return result
            }
            remaining.forEach { name -> loaded[name.lowercase(Locale.ROOT)]?.let { found[name] = it } }
        }
        return SculkResult.success(names.mapNotNull { name -> found[name]?.let { name to it } }.toMap())
    }

    override suspend fun findName(id: UUID): SculkResult<String?> {
        index.findName(id)?.let { return SculkResult.success(it) }
        return when (val result = findProfile(id)) {
            is SculkResult.Success -> SculkResult.success(result.value?.name)
            is SculkFailure -> result
        }
    }

    override suspend fun findProfile(id: UUID): SculkResult<MojangProfile?> {
        index.findProfile(id)?.let { return SculkResult.success(it) }
        return profiles.get(id) { key -> api.profile(key) }
    }

    override suspend fun findProfile(name: String): SculkResult<MojangProfile?> = when (val id = findId(name)) {
        is SculkResult.Success -> id.value?.let { findProfile(it) } ?: SculkResult.success(null)
        is SculkFailure -> id
    }

    override fun close() {
        ids.close()
        profiles.close()
    }

    override fun toString(): String = "Profiles(index=$index)"
}
