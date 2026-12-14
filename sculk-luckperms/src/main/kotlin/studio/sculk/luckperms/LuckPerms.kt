package studio.sculk.luckperms

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.integration.IntegrationLoader
import studio.sculk.permission.PermissionContext
import studio.sculk.permission.PermissionSubject
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * LuckPerms, reached through its API: the contexts it computes, users online or not, and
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

    /**
     * Sets [node] to [value] on user [id] in exactly [context], for [expiry] from now or for good when
     * it is null, and saves the user to LuckPerms's storage. Works for players online or not; one who
     * never joined is created with LuckPerms's defaults. Suspends while LuckPerms loads and saves the
     * user on its own threads, and tells other servers through LuckPerms's messaging service.
     *
     * A node already set for the same [context], and like this one temporary or permanent, is replaced,
     * so its value and expiry become these. Returns true when the user's own nodes changed. A [node]
     * that is blank or holds a space, or an [expiry] under one second, is `SculkFailure.InvalidInput`
     * and reaches no storage; a load or save failure is `SculkFailure.OperationFailed`.
     */
    public suspend fun setPermission(
        id: UUID,
        node: String,
        value: Boolean = true,
        context: PermissionContext = PermissionContext.EMPTY,
        expiry: Duration? = null,
    ): SculkResult<Boolean>

    /**
     * Removes [node] from user [id] in exactly [context], whether set true or false, temporary or
     * permanent, and saves the user as [setPermission] does. A node the user holds in another context,
     * or inherits from a group, stays. Returns true when the user held the node.
     */
    public suspend fun unsetPermission(id: UUID, node: String, context: PermissionContext = PermissionContext.EMPTY): SculkResult<Boolean>

    /**
     * Adds user [id] to [group] in exactly [context], for [expiry] from now or for good when it is
     * null, and saves the user as [setPermission] does, replacing a membership that is likewise
     * temporary or permanent. A group LuckPerms does not have is `SculkFailure.InvalidInput`. Returns
     * true when the user's own nodes changed.
     */
    public suspend fun addGroup(
        id: UUID,
        group: String,
        context: PermissionContext = PermissionContext.EMPTY,
        expiry: Duration? = null,
    ): SculkResult<Boolean>

    /**
     * Removes user [id] from [group] in exactly [context], temporary or permanent, and saves the user
     * as [setPermission] does. Removing the user's last group leaves LuckPerms's default. Returns true
     * when the user was in the group there.
     */
    public suspend fun removeGroup(id: UUID, group: String, context: PermissionContext = PermissionContext.EMPTY): SculkResult<Boolean>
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

/** Why a write's [name], a node or a group, or its [expiry] is refused before LuckPerms is reached; null when both are valid. */
internal fun writeInputFailure(kind: String, name: String, expiry: Duration? = null): SculkFailure? = when {
    name.isBlank() || name.any(Char::isWhitespace) -> SculkFailure.InvalidInput("LuckPerms $kind", "a $kind without spaces", "'$name'")

    // LuckPerms stores expiry in whole seconds, so a shorter one would be stored already expired.
    expiry != null && expiry < 1.seconds -> SculkFailure.InvalidInput("LuckPerms expiry", "at least one second", expiry.toString())

    else -> null
}
