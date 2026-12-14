package studio.sculk.profile.testing

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.profile.MojangProfile
import studio.sculk.profile.Profiles
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * [Profiles] over the accounts [add]ed, for tests of code that looks players up. Names match ignoring
 * case and a name that cannot be a Minecraft name finds nobody, as the real lookups do. While [failure]
 * is set every lookup returns it; after [close] every lookup returns [SculkFailure.Closed]. Thread-safe.
 */
@SculkExperimental
public class FakeProfiles(vararg accounts: MojangProfile) : Profiles {
    private val byId = ConcurrentHashMap<UUID, MojangProfile>()
    private val count = AtomicInteger()
    private val closed = AtomicBoolean()

    /** The failure every lookup returns while set, such as a [studio.sculk.profile.ProfileLookupFailed] for Mojang being down. */
    @Volatile
    public var failure: SculkFailure? = null

    init {
        accounts.forEach(::add)
    }

    /** How many lookups were made, a batch counting once. */
    public val lookups: Int get() = count.get()

    /** Makes [profile] findable by its UUID and name, replacing an account with the same UUID. */
    public fun add(profile: MojangProfile) {
        byId[profile.id] = profile
    }

    /** Forgets the account [id]. */
    public fun remove(id: UUID) {
        byId.remove(id)
    }

    override suspend fun findId(name: String): SculkResult<UUID?> = answer { byName(name)?.id }

    override suspend fun findIds(names: Collection<String>): SculkResult<Map<String, UUID>> =
        answer { names.mapNotNull { name -> byName(name)?.let { name to it.id } }.toMap() }

    override suspend fun findName(id: UUID): SculkResult<String?> = answer { byId[id]?.name }

    override suspend fun findProfile(id: UUID): SculkResult<MojangProfile?> = answer { byId[id] }

    override suspend fun findProfile(name: String): SculkResult<MojangProfile?> = answer { byName(name) }

    override fun close() {
        closed.set(true)
    }

    private fun byName(name: String): MojangProfile? {
        if (!NAME.matches(name)) return null
        val wanted = name.lowercase(Locale.ROOT)
        return byId.values.firstOrNull { it.name.lowercase(Locale.ROOT) == wanted }
    }

    private inline fun <T> answer(lookup: () -> T): SculkResult<T> {
        count.incrementAndGet()
        if (closed.get()) return SculkFailure.Closed("FakeProfiles")
        failure?.let { return it }
        return SculkResult.success(lookup())
    }

    private companion object {
        val NAME = Regex("[A-Za-z0-9_]{1,16}")
    }
}
