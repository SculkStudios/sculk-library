package studio.sculk.permission

import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable

/**
 * Something a [PermissionSubject] passes or fails: a [Permission] descriptor, a descriptor narrowed
 * to a context with [Permission.where], or a raw node from [node]. Immutable and safe to evaluate
 * from any thread the subject may be read on.
 */
@SculkStable
public sealed interface PermissionCheck {
    /** The node the check asks the platform about. */
    public val node: String

    /**
     * The [PermissionContext] keys the outcome depends on besides the node. When one changes for a
     * subject, anything that cached the outcome, such as a client's command tree, is stale.
     */
    public val contextKeys: Set<String>

    /** Whether [subject] passes the check. */
    public fun test(subject: PermissionSubject): Boolean

    @SculkStable
    public companion object {
        /**
         * A raw node, checked exactly as the platform checks any string: registered defaults and
         * children apply, and an unregistered node follows the platform's own rule.
         */
        public fun node(node: String): PermissionCheck = NodeCheck(node)

        /**
         * A check a subject passes when it passes any of [checks], such as a command root that should show
         * for anyone holding one of its subcommands. An [AnyOfPermission] among [checks] is flattened into
         * this one. Fewer than one check is a wiring bug and throws.
         */
        @SculkExperimental
        public fun anyOf(vararg checks: PermissionCheck): AnyOfPermission = AnyOfPermission.of(checks.asList())

        /** As [anyOf], for a collection built at runtime. */
        @SculkExperimental
        public fun anyOf(checks: Collection<PermissionCheck>): AnyOfPermission = AnyOfPermission.of(checks)
    }
}

/**
 * A [permission] held only in some contexts: the subject must hold it, and its context must have
 * each key in [conditions] set to one of the values listed for that key. A subject that reports no
 * value for a key, such as the console for a world, fails. Values compare exactly; platforms report
 * them in lower case.
 */
@SculkStable
public class ContextualPermission internal constructor(public val permission: Permission, conditions: Map<String, Set<String>>) :
    PermissionCheck {
    public val conditions: Map<String, Set<String>> = conditions.toMap()

    override val node: String get() = permission.node

    override val contextKeys: Set<String> get() = conditions.keys

    /** Narrows this check further: [key] must also be one of [values]. Constraining one key twice is a wiring bug and throws. */
    public fun where(key: String, vararg values: String): ContextualPermission {
        require(key.isNotBlank()) { "A context key cannot be blank." }
        require(values.isNotEmpty()) { "${permission.node} where $key needs at least one value." }
        require(key !in conditions) { "${permission.node} already constrains $key; list every allowed value in one where()." }
        return ContextualPermission(permission, conditions + (key to values.toSet()))
    }

    override fun test(subject: PermissionSubject): Boolean {
        val context = subject.permissionContext
        return conditions.all { (key, allowed) -> context[key] in allowed } && subject.hasPermission(permission)
    }

    override fun equals(other: Any?): Boolean = other is ContextualPermission && other.permission == permission &&
        other.conditions == conditions

    override fun hashCode(): Int = 31 * permission.hashCode() + conditions.hashCode()

    override fun toString(): String = "ContextualPermission(${permission.node} where $conditions)"
}

internal class NodeCheck(override val node: String) : PermissionCheck {
    init {
        require(node.isNotBlank()) { "A permission node cannot be blank." }
    }

    override val contextKeys: Set<String> get() = emptySet()

    override fun test(subject: PermissionSubject): Boolean = subject.hasPermission(node)

    override fun equals(other: Any?): Boolean = other is NodeCheck && other.node == node

    override fun hashCode(): Int = node.hashCode()

    override fun toString(): String = "PermissionCheck($node)"
}

/**
 * Passed when a subject passes any one of [checks], in order, stopping at the first that passes. Made
 * by [PermissionCheck.anyOf] or [PermissionGroup.anyChild]. Its [node] is every member's node joined by
 * ` or `, for help and manifests; it is not a node the platform knows, so check this value, never its
 * [node]. Immutable.
 */
@SculkExperimental
public class AnyOfPermission private constructor(checks: List<PermissionCheck>) : PermissionCheck {
    /** The checks any one of which is enough, without duplicates, in the order given. */
    public val checks: List<PermissionCheck> = checks.toList()

    override val node: String = this.checks.joinToString(" or ") { it.node }

    override val contextKeys: Set<String> = this.checks.flatMapTo(LinkedHashSet()) { it.contextKeys }

    override fun test(subject: PermissionSubject): Boolean = checks.any { it.test(subject) }

    override fun equals(other: Any?): Boolean = other is AnyOfPermission && other.checks == checks

    override fun hashCode(): Int = checks.hashCode()

    override fun toString(): String = "AnyOfPermission(${checks.joinToString { it.node }})"

    internal companion object {
        fun of(checks: Collection<PermissionCheck>): AnyOfPermission {
            val flat = checks.flatMap { if (it is AnyOfPermission) it.checks else listOf(it) }.distinct()
            require(flat.isNotEmpty()) { "anyOf needs at least one permission check." }
            return AnyOfPermission(flat)
        }
    }
}
