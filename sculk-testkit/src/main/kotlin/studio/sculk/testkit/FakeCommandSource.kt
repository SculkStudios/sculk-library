package studio.sculk.testkit

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.command.CommandSource
import studio.sculk.command.SenderKind
import studio.sculk.execution.ExecutionContext
import studio.sculk.permission.Permission
import studio.sculk.permission.PermissionContext
import studio.sculk.permission.PermissionResolver
import java.util.Locale
import java.util.UUID

/**
 * A [CommandSource] for tests: holds its permissions, records every message it is sent. A
 * permission of `*` grants everything not [denied][deny] by name, as an operator has. A [Permission]
 * descriptor it was not granted falls back to the descriptor's default, with `*` deciding whether it
 * is an operator. With descriptors [registered], a granted or denied parent passes its value to the
 * children it declares, and a raw node a descriptor is registered for is checked as that descriptor,
 * exactly as [PermissionResolver] documents. An [AnyOfPermission][studio.sculk.permission.AnyOfPermission], such as
 * `group.anyChild()`, passes when any one of its checks does under these same rules. Thread-safe.
 */
@SculkStable
public class FakeCommandSource(
    override val name: String = "Steve",
    override val kind: SenderKind = SenderKind.PLAYER,
    permissions: Set<String> = emptySet(),
    override val executionContext: ExecutionContext = ExecutionContext.Global,
    override val uniqueId: UUID? = if (kind.isPlayer) UUID.nameUUIDFromBytes("FakePlayer:$name".toByteArray()) else null,
    context: PermissionContext = PermissionContext.EMPTY,
    /** The language the sender's client reports; null as for the console. */
    override val locale: Locale? = null,
) : CommandSource {
    private val lock = Any()
    private val granted = permissions.toMutableSet()
    private val denied = mutableSetOf<String>()
    private val received = mutableListOf<Component>()

    @Volatile
    private var resolver = NONE

    /** Where the sender is, for contextual permissions; change it to move the sender. */
    @Volatile
    override var permissionContext: PermissionContext = context

    /**
     * The descriptors a server would have registered, such as a [PermissionGroup][studio.sculk.permission.PermissionGroup]'s
     * `permissions`: their children follow grants and denials as on a server. Empty by default, so
     * only the checked node, `*` and the checked descriptor's own default decide. Setting a list
     * that declares one node with two different descriptors throws [IllegalStateException].
     */
    @SculkExperimental
    public var registered: List<Permission>
        get() = resolver.permissions
        set(value) {
            resolver = PermissionResolver(value.distinct())
        }

    override val audience: Audience = object : Audience {
        override fun sendMessage(message: Component) {
            synchronized(lock) { received += message }
        }
    }

    override val platformSender: Any get() = this

    /** Every message sent so far, oldest first. */
    public val messages: List<Component> get() = synchronized(lock) { received.toList() }

    /** [messages] as plain text, for assertions that ignore colour. */
    public val plainMessages: List<String> get() = messages.map(PlainTextComponentSerializer.plainText()::serialize)

    override fun hasPermission(permission: String): Boolean {
        val descriptor = resolver.find(permission) ?: return synchronized(lock) { explicit(permission) } ?: false
        return hasPermission(descriptor)
    }

    override fun hasPermission(permission: Permission): Boolean = synchronized(lock) {
        resolver.holds(permission, operator = "*" in granted, explicit = ::explicit)
    }

    // The value a permissions plugin would set for the node: a denial beats a grant and `*`. Called holding lock.
    private fun explicit(node: String): Boolean? = when {
        node in denied -> false
        node in granted || "*" in granted -> true
        else -> null
    }

    /** Grants [permission], replacing a denial of it; `*` grants every node not denied. */
    public fun grant(permission: String) {
        synchronized(lock) {
            denied -= permission
            granted += permission
        }
    }

    /**
     * Refuses [permission], as a permissions plugin's explicit `false`: it wins over the
     * descriptor's default, over `*`, over a granted parent, and replaces a grant of the same node.
     * The [registered] children of a denied parent get the opposite of the value it declares for them.
     */
    @SculkExperimental
    public fun deny(permission: String) {
        synchronized(lock) {
            granted -= permission
            denied += permission
        }
    }

    /** Takes back a grant or a denial of [permission], so `*`, parents and defaults decide again. */
    public fun revoke(permission: String) {
        synchronized(lock) {
            granted -= permission
            denied -= permission
        }
    }

    /** Forgets every message received so far. */
    public fun clearMessages() {
        synchronized(lock) { received.clear() }
    }

    override fun toString(): String = "FakeCommandSource($kind $name)"

    @SculkStable
    public companion object {
        private val NONE = PermissionResolver(emptyList())

        /** The server console: every permission, no unique id. */
        public fun console(): FakeCommandSource = FakeCommandSource("Console", SenderKind.CONSOLE, setOf("*"))
    }
}
