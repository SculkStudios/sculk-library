package studio.sculk.luckperms.testing

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.luckperms.LuckPermsBridge
import studio.sculk.luckperms.LuckPermsUser
import studio.sculk.luckperms.NodeValue
import studio.sculk.luckperms.writeInputFailure
import studio.sculk.permission.Permission
import studio.sculk.permission.PermissionContext
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration

/**
 * A [LuckPermsBridge] for tests, holding users set up with [addUser]. A node, meta value, prefix or
 * suffix set for a context applies where every key of that context matches the query's, as in
 * LuckPerms; the server context applies to every query.
 *
 * Writes change the user's own nodes as LuckPerms would, read back through [FakeLuckPermsUser.nodes]
 * and every check; a temporary node keeps its expiry there and never lapses. Groups are names only:
 * [groups] lists the ones that exist, for [addGroup], and a group passes on no nodes, so set on the
 * user what a check should see. Loading or writing an unknown user fails with
 * `SculkFailure.OperationFailed`, since the fake has no storage to create one from. Thread-safe.
 */
@SculkExperimental
public class FakeLuckPerms(override val serverContext: PermissionContext = PermissionContext.EMPTY) : LuckPermsBridge {
    private val users = ConcurrentHashMap<UUID, FakeLuckPermsUser>()

    /** Users [user] was asked for, in order: what a test checks to prove a load happened. */
    public val loads: List<UUID> get() = loaded.toList()
    private val loaded = CopyOnWriteArrayList<UUID>()

    /** The groups that exist, compared ignoring case; holds `default`, as LuckPerms always does. */
    public val groups: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { add("default") }

    /** While set, every write with valid input fails with it and changes nothing, as a storage failure would. */
    @Volatile public var failWrites: SculkFailure? = null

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
        return users[id]?.let { SculkResult.success(it) } ?: unknown(id)
    }

    override suspend fun setPermission(
        id: UUID,
        node: String,
        value: Boolean,
        context: PermissionContext,
        expiry: Duration?,
    ): SculkResult<Boolean> {
        writeInputFailure("node", node, expiry)?.let { return it }
        return write(id) { it.replace(node, value, context, expiry) }
    }

    override suspend fun unsetPermission(id: UUID, node: String, context: PermissionContext): SculkResult<Boolean> {
        writeInputFailure("node", node)?.let { return it }
        return write(id) { it.remove(node, context) }
    }

    override suspend fun addGroup(id: UUID, group: String, context: PermissionContext, expiry: Duration?): SculkResult<Boolean> {
        writeInputFailure("group", group, expiry)?.let { return it }
        if (groups.none { it.equals(group, ignoreCase = true) }) {
            return SculkFailure.InvalidInput("LuckPerms group", "a group LuckPerms has", "'$group'")
        }
        return write(id) { it.replace(groupNode(group), true, context, expiry) }
    }

    override suspend fun removeGroup(id: UUID, group: String, context: PermissionContext): SculkResult<Boolean> {
        writeInputFailure("group", group)?.let { return it }
        return write(id) { it.remove(groupNode(group), context) }
    }

    private inline fun write(id: UUID, change: (FakeLuckPermsUser) -> Boolean): SculkResult<Boolean> {
        failWrites?.let { return it }
        val user = users[id] ?: return unknown(id)
        return SculkResult.success(change(user))
    }

    private fun unknown(id: UUID) = SculkFailure.OperationFailed(
        "load LuckPerms user $id",
        IllegalStateException("FakeLuckPerms has no user $id; add it first."),
    )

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

    /** Group names [inherits] answers true for in every context, besides the primary group. */
    public val groups: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * The user's own nodes, oldest first: those [set] and those written through [FakeLuckPerms]. A
     * group membership is the node `group.<name>`, as in LuckPerms.
     */
    public val nodes: List<Node> get() = state.nodes.map { Node(it.key, it.value.toBoolean(), it.context, it.expiry) }

    /** One of the user's own nodes: [expiry] is how long it was granted for, null when it is permanent. */
    @SculkExperimental
    public data class Node(
        public val key: String,
        public val value: Boolean,
        public val context: PermissionContext,
        public val expiry: Duration? = null,
    )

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

    override fun inherits(group: String): Boolean = inherits(group, permissionContext)

    override fun inContext(context: PermissionContext): LuckPermsUser = View(this, context)

    override fun hasPermission(permission: String): Boolean = value(permission) == NodeValue.TRUE

    override fun hasPermission(permission: Permission): Boolean = value(permission.node).asBoolean() ?: permission.default.appliesTo(false)

    override fun toString(): String = "FakeLuckPermsUser(${username ?: uniqueId})"

    private fun inherits(group: String, query: PermissionContext): Boolean = group.equals(primaryGroup, ignoreCase = true) ||
        groups.any { it.equals(group, ignoreCase = true) } ||
        state.find(state.nodes, groupNode(group), query) == "true"

    /** Replaces the node of [key] and [context] that is, like this one, temporary or permanent; true unless it was already so. */
    internal fun replace(key: String, value: Boolean, context: PermissionContext, expiry: Duration?): Boolean = synchronized(state) {
        val same = { entry: Entry -> entry.matches(key, context) && (entry.expiry == null) == (expiry == null) }
        val existing = state.nodes.filter(same)
        if (expiry == null && existing.size == 1 && existing.single().value == value.toString()) return false
        state.nodes.removeIf(same)
        state.nodes += Entry(key, value.toString(), context, expiry)
        true
    }

    /** Removes every node of [key] in exactly [context]; true when there was one. */
    internal fun remove(key: String, context: PermissionContext): Boolean = synchronized(state) {
        state.nodes.removeIf { it.matches(key, context) }
    }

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

        override fun inherits(group: String): Boolean = user.inherits(group, permissionContext)

        override fun inContext(context: PermissionContext): LuckPermsUser = View(user, context)

        override fun hasPermission(permission: String): Boolean = value(permission) == NodeValue.TRUE

        override fun hasPermission(permission: Permission): Boolean =
            value(permission.node).asBoolean() ?: permission.default.appliesTo(false)
    }

    private class Entry(val key: String, val value: String, val context: PermissionContext, val expiry: Duration? = null) {
        fun matches(key: String, context: PermissionContext): Boolean = this.key.equals(key, ignoreCase = true) && this.context == context
    }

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

/** The node LuckPerms keeps a membership of [group] as. */
private fun groupNode(group: String): String = "group.${group.lowercase(Locale.ROOT)}"
