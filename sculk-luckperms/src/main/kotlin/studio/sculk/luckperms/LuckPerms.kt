package studio.sculk.luckperms

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.integration.IntegrationLoader
import studio.sculk.permission.PermissionContext
import studio.sculk.permission.PermissionSubject
import java.util.UUID

/**
 * LuckPerms, reached through its API (ADR-0040): the contexts it computes, users online or not, and
 * their permissions, meta and groups. Get one with [luckPerms].
 *
 * Contexts are LuckPerms's own: its keys and values, such as `world=world_nether` on Paper, not the
 * world keys a platform [PermissionContext] reports. A key LuckPerms holds several values for shows
 * the lowest in sort order.
 *
 * Thread-safe. Nothing here blocks: [user] suspends while LuckPerms loads a user on its own storage
 * threads, and every other member reads LuckPerms's in-memory caches.
 */
@SculkExperimental
public interface LuckPermsBridge {
    /** The contexts every check on this server applies, such as `server`. */
    public val serverContext: PermissionContext

    /**
     * The contexts LuckPerms computes for the online player [player] now. A player LuckPerms has not
     * loaded, because they are offline, fails with `SculkFailure.InvalidInput`.
     */
    public fun contexts(player: UUID): SculkResult<PermissionContext>

    /** The user [id] when LuckPerms already holds them in memory, as it does for online players; null otherwise. */
    public fun loadedUser(id: UUID): LuckPermsUser?

    /**
     * The user [id], from memory or loaded from LuckPerms's storage. Suspends while it loads and never
     * blocks the calling thread. A user who never joined loads with LuckPerms's defaults. A storage
     * failure is a `SculkFailure.OperationFailed`.
     */
    public suspend fun user(id: UUID): SculkResult<LuckPermsUser>
}

/**
 * One LuckPerms user as a [PermissionSubject]: every check goes to LuckPerms's cached data for the
 * user's query options. An online user is checked in their current contexts, an offline one in the
 * [server context][LuckPermsBridge.serverContext], and one from [inContext] in exactly the given
 * contexts.
 *
 * A descriptor check uses the user's own value where LuckPerms sets one and otherwise the
 * descriptor's default for a non-operator: LuckPerms does not know Bukkit's operator list or plugin
 * defaults for a user who is offline. Thread-safe; reads never block.
 */
@SculkExperimental
public interface LuckPermsUser : PermissionSubject {
    public val uniqueId: UUID

    /** The last name LuckPerms saw for the user, or null when it never saw one. */
    public val username: String?

    /** The user's primary group in these contexts. */
    public val primaryGroup: String

    /** The highest-priority prefix in these contexts, or null. */
    public val prefix: String?

    /** The highest-priority suffix in these contexts, or null. */
    public val suffix: String?

    /** What LuckPerms sets [node] to in these contexts, inherited from groups included. */
    public fun value(node: String): NodeValue

    /** The meta value for [key] in these contexts, or null. */
    public fun meta(key: String): String?

    /** Whether the user is in [group], directly or through another group, in these contexts. */
    public fun inherits(group: String): Boolean

    /** This user, checked in exactly [context] instead: for a world or server they are not in. */
    public fun inContext(context: PermissionContext): LuckPermsUser
}

/** A node's value in LuckPerms: set true, set false, or not set at all. */
@SculkExperimental
public enum class NodeValue {
    TRUE,
    FALSE,
    UNDEFINED,
    ;

    /** True, false, or null when [UNDEFINED]. */
    public fun asBoolean(): Boolean? = when (this) {
        TRUE -> true
        FALSE -> false
        UNDEFINED -> null
    }
}

/**
 * LuckPerms, when the plugin is installed and enabled; otherwise a `SculkFailure.MissingIntegration`.
 * A plugin calling this from `onEnable` lists LuckPerms under `softdepend`, so LuckPerms enables
 * first. The integration's classes must be loaded with the plugin's own classes (shaded), since a
 * library class loader cannot see other plugins.
 */
@SculkExperimental
public fun luckPerms(): SculkResult<LuckPermsBridge> = IntegrationLoader.load(
    integration = "LuckPerms",
    probe = "net.luckperms.api.LuckPermsProvider",
    anchor = LuckPermsBridge::class.java,
    adapter = "LuckPermsAdapter",
    type = LuckPermsBridge::class.java,
)
