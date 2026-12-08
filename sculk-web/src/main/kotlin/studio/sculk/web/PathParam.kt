package studio.sculk.web

import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/**
 * A typed path parameter, named in a route pattern as `{name}`, or as `{name...}` for the rest of the
 * path. A segment the parameter cannot parse means the route does not match, so `/packs/{id}` with
 * an [int] parameter answers `/packs/abc` with 404, never with a handler call.
 *
 * Read the value in a handler with [WebRequest.param]. Segments arrive percent-decoded once.
 */
@SculkExperimental
public class PathParam<T : Any> private constructor(
    public val name: String,
    /** What the parameter accepts, for messages. */
    public val type: String,
    internal val isRest: Boolean,
    private val parser: (String) -> T?,
) {
    init {
        require(NAME.matches(name)) { "A path parameter name is 1 to 32 letters, digits or '_', starting with a letter, not '$name'." }
    }

    internal fun parse(segment: String): T? = parser(segment)

    override fun toString(): String = "PathParam($name: $type)"

    @SculkExperimental
    public companion object {
        private val NAME = Regex("""[A-Za-z][A-Za-z0-9_]{0,31}""")

        /**
         * A non-empty segment other than `.` or `..` that holds no `/` or `\` once decoded, so the value
         * can never name another directory. It is still not a file name: to serve files, take the
         * rest of the path with [path] and resolve it through [FileRoot].
         */
        public fun string(name: String): PathParam<String> = PathParam(name, "string", false) { segment ->
            segment.takeUnless { it == "." || it == ".." || '/' in it || '\\' in it }
        }

        /** A decimal [Int]. */
        public fun int(name: String): PathParam<Int> = PathParam(name, "int", false) { it.toIntOrNull() }

        /** A decimal [Long]. */
        public fun long(name: String): PathParam<Long> = PathParam(name, "long", false) { it.toLongOrNull() }

        /** A UUID in its canonical 36-character form. */
        public fun uuid(name: String): PathParam<UUID> = PathParam(name, "uuid", false) { segment ->
            if (segment.length != UUID_LENGTH) null else runCatching { UUID.fromString(segment) }.getOrNull()
        }

        /** A segment [parse] accepts; [parse] returns null to refuse it and must not throw. */
        public fun <T : Any> of(name: String, type: String, parse: (String) -> T?): PathParam<T> = PathParam(name, type, false, parse)

        /**
         * The rest of the path, as `{name...}` at the end of a pattern, checked by [SafePath]: a request
         * whose rest is not a safe relative path does not match.
         */
        public fun path(name: String): PathParam<SafePath> = PathParam(name, "path", true) { SafePath.parseOrNull(it) }

        private const val UUID_LENGTH = 36
    }
}
