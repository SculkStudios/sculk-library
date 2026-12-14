package studio.sculk.luckperms

import kotlinx.coroutines.future.await
import net.luckperms.api.LuckPerms
import net.luckperms.api.LuckPermsProvider
import net.luckperms.api.context.ContextSet
import net.luckperms.api.context.ImmutableContextSet
import net.luckperms.api.model.data.NodeMap
import net.luckperms.api.model.group.Group
import net.luckperms.api.model.user.User
import net.luckperms.api.node.Node
import net.luckperms.api.node.NodeBuilder
import net.luckperms.api.node.types.InheritanceNode
import net.luckperms.api.query.QueryOptions
import net.luckperms.api.util.Tristate
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.flatMap
import studio.sculk.permission.Permission
import studio.sculk.permission.PermissionContext
import java.util.Locale
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.toJavaDuration

/** The [LuckPermsBridge] over the real API; loaded by name only once LuckPerms's classes are present. */
internal class LuckPermsAdapter : LuckPermsBridge {
    private val api: LuckPerms = LuckPermsProvider.get()

    override val serverContext: PermissionContext get() = api.contextManager.staticContext.toPermissionContext()

    override fun contexts(player: UUID): SculkResult<PermissionContext> {
        val user = api.userManager.getUser(player) ?: return notLoaded(player)
        val context = api.contextManager.getContext(user).orElse(null) ?: return notLoaded(player)
        return SculkResult.success(context.toPermissionContext())
    }

    override fun loadedUser(id: UUID): LuckPermsUser? {
        val user: User = api.userManager.getUser(id) ?: return null
        return AdaptedUser(api, user, null)
    }

    override suspend fun user(id: UUID): SculkResult<LuckPermsUser> {
        loadedUser(id)?.let { return SculkResult.success(it) }
        return SculkResult.catching("load LuckPerms user $id") { AdaptedUser(api, api.userManager.loadUser(id).await(), null) }
    }

    override suspend fun setPermission(
        id: UUID,
        node: String,
        value: Boolean,
        context: PermissionContext,
        expiry: Duration?,
    ): SculkResult<Boolean> {
        writeInputFailure("node", node, expiry)?.let { return it }
        val built = Node.builder(node).value(value).context(context.toContextSet()).lasting(expiry).build()
        return modify(id, "set $node on LuckPerms user $id") { it.replace(built) }
    }

    override suspend fun unsetPermission(id: UUID, node: String, context: PermissionContext): SculkResult<Boolean> {
        writeInputFailure("node", node)?.let { return it }
        val contexts = context.toContextSet()
        return modify(id, "unset $node on LuckPerms user $id") { data ->
            data.removeEvery { it.key.equals(node, ignoreCase = true) && it.contexts == contexts }
        }
    }

    override suspend fun addGroup(id: UUID, group: String, context: PermissionContext, expiry: Duration?): SculkResult<Boolean> {
        writeInputFailure("group", group, expiry)?.let { return it }
        return findGroup(group).flatMap { found ->
            found ?: return@flatMap SculkFailure.InvalidInput("LuckPerms group", "a group LuckPerms has", "'$group'")
            val built = InheritanceNode.builder(found).context(context.toContextSet()).lasting(expiry).build()
            modify(id, "add LuckPerms user $id to $group") { it.replace(built) }
        }
    }

    override suspend fun removeGroup(id: UUID, group: String, context: PermissionContext): SculkResult<Boolean> {
        writeInputFailure("group", group)?.let { return it }
        val contexts = context.toContextSet()
        return modify(id, "remove LuckPerms user $id from $group") { data ->
            data.removeEvery { it is InheritanceNode && it.groupName.equals(group, ignoreCase = true) && it.contexts == contexts }
        }
    }

    // Every group is in memory once LuckPerms enables; one created on another server since is loaded from storage.
    private suspend fun findGroup(name: String): SculkResult<Group?> = SculkResult.catching("load LuckPerms group $name") {
        val key = name.lowercase(Locale.ROOT)
        api.groupManager.getGroup(key) ?: api.groupManager.loadGroup(key).await().orElse(null)
    }

    /**
     * Loads user [id], applies [change] on LuckPerms's thread and saves the user, as LuckPerms's
     * `modifyUser` does for online and offline users alike. A change is pushed to other servers, as
     * LuckPerms's own commands push theirs.
     */
    private suspend fun modify(id: UUID, what: String, change: (NodeMap) -> Boolean): SculkResult<Boolean> = SculkResult.catching(what) {
        var changed = false
        var modified: User? = null
        api.userManager.modifyUser(id) { user ->
            changed = change(user.data())
            modified = user
        }.await()
        // The future's completion orders these reads after the writes on LuckPerms's thread.
        val user = modified
        if (changed && user != null) api.messagingService.ifPresent { it.pushUserUpdate(user) }
        changed
    }

    private fun notLoaded(player: UUID) = SculkFailure.InvalidInput("LuckPerms contexts", "an online player", player.toString())
}

/** This builder lasting [expiry] from now, or for good when it is null. */
private fun NodeBuilder<*, *>.lasting(expiry: Duration?): NodeBuilder<*, *> = if (expiry == null) this else expiry(expiry.toJavaDuration())

/** Replaces a node of [node]'s key and contexts that is, like it, temporary or permanent; true unless it was already there as it is. */
private fun NodeMap.replace(node: Node): Boolean {
    val same = { held: Node ->
        held.key.equals(node.key, ignoreCase = true) && held.contexts == node.contexts && held.hasExpiry() == node.hasExpiry()
    }
    val existing = toCollection().filter(same)
    if (!node.hasExpiry() && existing.size == 1 && existing.single().value == node.value) return false
    clear { same(it) }
    add(node)
    return true
}

/** Removes every node that [matches]; true when there was one. */
private fun NodeMap.removeEvery(matches: (Node) -> Boolean): Boolean {
    if (toCollection().none(matches)) return false
    clear { matches(it) }
    return true
}

private fun PermissionContext.toContextSet(): ImmutableContextSet {
    val set = ImmutableContextSet.builder()
    keys.forEach { key -> this[key]?.let { set.add(key, it) } }
    return set.build()
}

private class AdaptedUser(private val api: LuckPerms, private val user: User, private val fixed: QueryOptions?) : LuckPermsUser {
    // Read per call: an online player's contexts change as they move, and LuckPerms caches them.
    private val options: QueryOptions
        get() = fixed ?: api.contextManager.getQueryOptions(user).orElseGet { api.contextManager.staticQueryOptions }

    override val uniqueId: UUID get() = user.uniqueId

    override val username: String? get() = user.username

    override val primaryGroup: String get() = user.cachedData.getMetaData(options).primaryGroup ?: user.primaryGroup

    override val prefix: String? get() = user.cachedData.getMetaData(options).prefix

    override val suffix: String? get() = user.cachedData.getMetaData(options).suffix

    override val permissionContext: PermissionContext get() = options.context().toPermissionContext()

    override fun value(node: String): NodeValue = when (user.cachedData.getPermissionData(options).checkPermission(node)) {
        Tristate.TRUE -> NodeValue.TRUE
        Tristate.FALSE -> NodeValue.FALSE
        Tristate.UNDEFINED -> NodeValue.UNDEFINED
    }

    override fun meta(key: String): String? = user.cachedData.getMetaData(options).getMetaValue(key)

    override fun inherits(group: String): Boolean = user.getInheritedGroups(options).any { it.name.equals(group, ignoreCase = true) }

    override fun inContext(context: PermissionContext): LuckPermsUser =
        AdaptedUser(api, user, QueryOptions.contextual(context.toContextSet()))

    override fun hasPermission(permission: String): Boolean = value(permission) == NodeValue.TRUE

    override fun hasPermission(permission: Permission): Boolean =
        value(permission.node).asBoolean() ?: permission.default.appliesTo(operator = false)

    override fun toString(): String = "LuckPermsUser(${user.username ?: user.uniqueId})"
}

internal fun ContextSet.toPermissionContext(): PermissionContext =
    PermissionContext(toMap().mapNotNull { (key, values) -> values.minOrNull()?.let { key to it } }.toMap())
