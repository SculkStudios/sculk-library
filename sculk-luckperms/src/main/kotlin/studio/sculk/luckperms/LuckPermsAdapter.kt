package studio.sculk.luckperms

import kotlinx.coroutines.future.await
import net.luckperms.api.LuckPerms
import net.luckperms.api.LuckPermsProvider
import net.luckperms.api.context.ContextSet
import net.luckperms.api.context.ImmutableContextSet
import net.luckperms.api.model.user.User
import net.luckperms.api.query.QueryOptions
import net.luckperms.api.util.Tristate
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.permission.Permission
import studio.sculk.permission.PermissionContext
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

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
        return try {
            SculkResult.success(AdaptedUser(api, api.userManager.loadUser(id).await(), null))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            SculkFailure.OperationFailed("load LuckPerms user $id", failure)
        }
    }

    private fun notLoaded(player: UUID) = SculkFailure.InvalidInput("LuckPerms contexts", "an online player", player.toString())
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

    override fun inContext(context: PermissionContext): LuckPermsUser {
        val set = ImmutableContextSet.builder()
        context.keys.forEach { key -> context[key]?.let { set.add(key, it) } }
        return AdaptedUser(api, user, QueryOptions.contextual(set.build()))
    }

    override fun hasPermission(permission: String): Boolean = value(permission) == NodeValue.TRUE

    override fun hasPermission(permission: Permission): Boolean =
        value(permission.node).asBoolean() ?: permission.default.appliesTo(operator = false)

    override fun toString(): String = "LuckPermsUser(${user.username ?: user.uniqueId})"
}

internal fun ContextSet.toPermissionContext(): PermissionContext =
    PermissionContext(toMap().mapNotNull { (key, values) -> values.minOrNull()?.let { key to it } }.toMap())
