package studio.sculk.resourcepack.model

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/**
 * A resource location, `namespace:path`, as a pack names its assets. Both parts are checked when it is made,
 * so a path built from one can never leave its namespace's directory: the namespace is `a-z`, `0-9`, `_`, `-`,
 * `.`; the path adds `/` but has no empty, `.` or `..` segment and does not start or end with `/`.
 */
@SculkExperimental
public class ResourceId private constructor(public val namespace: String, public val path: String) : Comparable<ResourceId> {
    /** The file this id names under `assets/<namespace>/<kind>/`, with [extension]: `assets/demo/models/item/ruby.json`. */
    public fun file(kind: String, extension: String): String = "assets/$namespace/$kind/$path$extension"

    /** This id with [prefix] before its path: `demo:ruby` with `item/` is `demo:item/ruby`. */
    public fun withPrefix(prefix: String): ResourceId = of(namespace, prefix + path)

    override fun compareTo(other: ResourceId): Int = compareValuesBy(this, other, ResourceId::namespace, ResourceId::path)

    override fun equals(other: Any?): Boolean = other is ResourceId && other.namespace == namespace && other.path == path

    override fun hashCode(): Int = namespace.hashCode() * 31 + path.hashCode()

    /** `namespace:path`. */
    override fun toString(): String = "$namespace:$path"

    @SculkExperimental
    public companion object {
        /** The longest id, in characters, either part included. */
        public const val MAX_LENGTH: Int = 256

        private val NAMESPACE = Regex("[a-z0-9_.-]+")
        private val PATH = Regex("[a-z0-9_./-]+")

        /** Whether [namespace] is a valid namespace (not `.` or `..`). */
        public fun isNamespace(namespace: String): Boolean =
            namespace.length in 1..MAX_LENGTH && NAMESPACE.matches(namespace) && namespace != "." && namespace != ".."

        /** Whether [path] is a valid resource path. */
        public fun isPath(path: String): Boolean =
            path.length in 1..MAX_LENGTH && PATH.matches(path) && path.split('/').none { it.isEmpty() || it == "." || it == ".." }

        /** The id [namespace]:[path]; either part invalid throws [IllegalArgumentException]. */
        public fun of(namespace: String, path: String): ResourceId {
            require(isNamespace(namespace)) { "A namespace is 1 to $MAX_LENGTH of a-z, 0-9, '_', '-', '.', not '$namespace'." }
            require(isPath(path)) {
                "A resource path is 1 to $MAX_LENGTH of a-z, 0-9, '_', '-', '.', '/' with no empty, '.' or '..' segment, not '$path'."
            }
            return ResourceId(namespace, path)
        }

        /** `namespace:path`, or `path` in the `minecraft` namespace; anything invalid throws [IllegalArgumentException]. */
        public fun of(id: String): ResourceId = if (':' in id) of(id.substringBefore(':'), id.substringAfter(':')) else of("minecraft", id)

        /** [of] for text from outside the code: fails with [SculkFailure.InvalidInput] instead of throwing. */
        public fun parse(id: String): SculkResult<ResourceId> = try {
            SculkResult.success(of(id))
        } catch (invalid: IllegalArgumentException) {
            SculkFailure.InvalidInput("resource id", "namespace:path", id.take(MAX_LENGTH))
        }
    }
}
