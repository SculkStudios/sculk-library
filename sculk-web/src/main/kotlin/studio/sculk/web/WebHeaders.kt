package studio.sculk.web

import studio.sculk.annotation.SculkExperimental

/** Request headers, names compared without case, values in the order they arrived. */
@SculkExperimental
public class WebHeaders(entries: List<Pair<String, String>>) {
    private val byName: Map<String, List<String>> = entries.groupBy({ it.first.lowercase() }, { it.second })

    /** The first value of [name], or null. */
    public fun first(name: String): String? = byName[name.lowercase()]?.firstOrNull()

    /** Every value of [name], in order. */
    public fun all(name: String): List<String> = byName[name.lowercase()].orEmpty()

    /** Every header name, lower case. */
    public fun names(): Set<String> = byName.keys

    override fun toString(): String = "WebHeaders(${byName.keys})"

    @SculkExperimental
    public companion object {
        public val NONE: WebHeaders = WebHeaders(emptyList())

        private val TOKEN = Regex("""[!#$%&'*+.^_`|~0-9A-Za-z-]+""")

        /** Throws [IllegalArgumentException] unless [name] is a header name and [value] holds no line break or NUL. */
        public fun requireValid(name: String, value: String) {
            require(TOKEN.matches(name)) { "'$name' is not a header name." }
            require(value.none { it == '\r' || it == '\n' || it == '\u0000' }) { "The value of header $name holds a line break or NUL." }
        }
    }
}
