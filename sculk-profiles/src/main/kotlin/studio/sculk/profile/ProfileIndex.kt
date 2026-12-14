package studio.sculk.profile

import studio.sculk.annotation.SculkExperimental
import java.util.Locale
import java.util.UUID

/**
 * Accounts this server already knows, asked before Mojang: on Paper, the players online and the
 * server's user cache (`sculk-profiles-paper`). An index answers only what it holds and null for
 * everything else; it never reaches the network. [Profiles] call it from a coroutine on any thread,
 * so an implementation that reads files moves to an I/O context itself, and every member is thread-safe.
 */
@SculkExperimental
public interface ProfileIndex {
    /** The UUID of the account the server knows as [name], ignoring case, or null. */
    public suspend fun findId(name: String): UUID?

    /** The name the server knows the account [id] by, or null. */
    public suspend fun findName(id: UUID): String?

    /** The account [id] with its skin textures, or null when the server does not hold its textures. */
    public suspend fun findProfile(id: UUID): MojangProfile?

    @SculkExperimental
    public companion object {
        /** An index that knows nobody: every lookup goes to Mojang. */
        public val NONE: ProfileIndex = of(emptyList())

        /** An index of [profiles], such as accounts a plugin keeps in its own database. */
        public fun of(profiles: Collection<MojangProfile>): ProfileIndex = FixedIndex(profiles.toList())
    }
}

private class FixedIndex(profiles: List<MojangProfile>) : ProfileIndex {
    private val byId = profiles.associateBy { it.id }
    private val byName = profiles.associateBy { it.name.lowercase(Locale.ROOT) }

    override suspend fun findId(name: String): UUID? = byName[name.lowercase(Locale.ROOT)]?.id

    override suspend fun findName(id: UUID): String? = byId[id]?.name

    override suspend fun findProfile(id: UUID): MojangProfile? = byId[id]?.takeIf { it.textures != null }

    override fun toString(): String = "ProfileIndex(${byId.size} profiles)"
}
