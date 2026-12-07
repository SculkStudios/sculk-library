package studio.sculk.luckperms.testing

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.luckperms.LuckPermsBridge
import studio.sculk.luckperms.LuckPermsUser
import studio.sculk.luckperms.NodeValue
import studio.sculk.permission.Permission
import studio.sculk.permission.PermissionContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A [LuckPermsBridge] for tests, holding users set up with [addUser]. A node, meta value, prefix or
 * suffix set for a context applies where every key of that context matches the query's, as in
 * LuckPerms; the server context applies to every query.
 *
 * It has no groups of its own: [FakeLuckPermsUser.groups] are names for [LuckPermsUser.inherits] and
 * pass on no nodes, so set on the user what a check should see. Loading an unknown user fails with
 * `SculkFailure.OperationFailed`, since the fake has no storage to create one from. Thread-safe.
 */
@SculkExperimental
public class FakeLuckPerms(override val serverContext: PermissionContext = PermissionContext.EMPTY) : LuckPermsBridge {
    private val users = ConcurrentHashMap<UUID, FakeLuckPermsUser>()

    /** Users [user] was asked for, in order: what a test checks to prove a load happened. */
    public val loads: List<UUID> get() = loaded.toList()
    private val loaded = CopyOnWriteArrayList<UUID>()

    /**
     * Adds a user. An [online] user is in memory, as [loadedUser] and [contexts] expect, and checked
     * in [context] merged over the server context.
     */
    public fun addUser(
        id: UUID,
        username: String? = null,
        primaryGroup: String = "default",
        online: Boolean = false,
        context: PermissionContext = PermissionContext.EMPTY,
    ): FakeLuckPermsUser {
        val user = FakeLuckPermsUser(id, username, primaryGroup, online, merge(context))
        check(users.putIfAbsent(id, user) == null) { "User $id was added twice." }
        return user
    }

    override fun contexts(player: UUID): SculkResult<PermissionContext> {
        val user =
            users[player]?.takeIf { it.online }
                ?: return SculkFailure.InvalidInput("LuckPerms contexts", "an online player", player.toString())
        return SculkResult.success(user.permissionContext)
    }

    override fun loadedUser(id: UUID): LuckPermsUser? = users[id]?.takeIf { it.online }

    override suspend fun user(id: UUID): SculkResult<LuckPermsUser> {
        loaded += id
        return users[id]?.let { SculkResult.success(it) }
            ?: SculkFailure.OperationFailed(
                "load LuckPerms user $id",
                IllegalStateException("FakeLuckPerms has no user $id; add it first."),
            )
    }

    private fun merge(context: PermissionContext): PermissionContext = PermissionContext(
        serverContext.keys.associateWith {
            serverContext[it].orEmpty()
        } + context.keys.associateWith { context[it].orEmpty() },
    )
}

/** A user of [FakeLuckPerms], whose nodes, meta and groups a test sets. Thread-safe. */
@SculkExperimental
public class FakeLuckPermsUser internal constructor(
    override val uniqueId: UUID,
    override val username: String?,
    override val primaryGroup: String,
    internal val online: Boolean,
    override val permissionContext: PermissionContext,
) : LuckPermsUser {
    private val state = State()

    /** Group names [inherits] answers true for, besides the primary group. */
    public val groups: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Sets [node] to [value] where [context] matches. */
    public fun set(node: String, value: Boolean, context: PermissionContext = PermissionContext.EMPTY): FakeLuckPermsUser = apply {
        state.nodes += Entry(node, value.toString(), context)
    }

    /** Sets meta [key] to [value] where [context] matches. */
    public fun setMeta(key: String, value: String, context: PermissionContext = PermissionContext.EMPTY): FakeLuckPermsUser = apply {
        state.meta += Entry(key, value, context)
    }

    /** Sets the prefix and suffix where [context] matches; null leaves one unset. */
    public fun setAffixes(prefix: String?, suffix: String?, context: PermissionContext = PermissionContext.EMPTY): FakeLuckPermsUser =
        apply {
            prefix?.let { state.meta += Entry(PREFIX, it, context) }
            suffix?.let { state.meta += Entry(SUFFIX, it, context) }
        }

    override val prefix: String? get() = state.find(state.meta, PREFIX, permissionContext)

    override val suffix: String? get() = state.find(state.meta, SUFFIX, permissionContext)

    override fun value(node: String): NodeValue = when (state.find(state.nodes, node, permissionContext)) {
        "true" -> NodeValue.TRUE
        "false" -> NodeValue.FALSE
        else -> NodeValue.UNDEFINED
    }

    override fun meta(key: String): String? = state.find(state.meta, key, permissionContext)

    override fun inherits(group: String): Boolean =
        group.equals(primaryGroup, ignoreCase = true) || groups.any { it.equals(group, ignoreCase = true) }

    override fun inContext(context: PermissionContext): LuckPermsUser = View(this, context)

    override fun hasPermission(permission: String): Boolean = value(permission) == NodeValue.TRUE

    override fun hasPermission(permission: Permission): Boolean = value(permission.node).asBoolean() ?: permission.default.appliesTo(false)

    override fun toString(): String = "FakeLuckPermsUser(${username ?: uniqueId})"

    private class View(private val user: FakeLuckPermsUser, override val permissionContext: PermissionContext) : LuckPermsUser {
        override val uniqueId: UUID get() = user.uniqueId
        override val username: String? get() = user.username
        override val primaryGroup: String get() = user.primaryGroup
        override val prefix: String? get() = user.state.find(user.state.meta, PREFIX, permissionContext)
        override val suffix: String? get() = user.state.find(user.state.meta, SUFFIX, permissionContext)

        override fun value(node: String): NodeValue = when (user.state.find(user.state.nodes, node, permissionContext)) {
            "true" -> NodeValue.TRUE
            "false" -> NodeValue.FALSE
            else -> NodeValue.UNDEFINED
        }

        override fun meta(key: String): String? = user.state.find(user.state.meta, key, permissionContext)

        override fun inherits(group: String): Boolean = user.inherits(group)

        override fun inContext(context: PermissionContext): LuckPermsUser = View(user, context)

        override fun hasPermission(permission: String): Boolean = value(permission) == NodeValue.TRUE

        override fun hasPermission(permission: Permission): Boolean =
            value(permission.node).asBoolean() ?: permission.default.appliesTo(false)
    }

    private class Entry(val key: String, val value: String, val context: PermissionContext)

    private class State {
        val nodes = CopyOnWriteArrayList<Entry>()
        val meta = CopyOnWriteArrayList<Entry>()

        // The most specific matching entry wins, the latest among equals, as a narrower context does in LuckPerms.
        fun find(entries: List<Entry>, key: String, query: PermissionContext): String? = entries
            .withIndex()
            .filter { (_, entry) -> entry.key == key && entry.context.keys.all { query[it] == entry.context[it] } }
            .maxWithOrNull(compareBy({ it.value.context.keys.size }, { it.index }))
            ?.value?.value
    }

    private companion object {
        const val PREFIX = "\u0000prefix"
        const val SUFFIX = "\u0000suffix"
    }
}
