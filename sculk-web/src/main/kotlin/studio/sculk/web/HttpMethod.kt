package studio.sculk.web

import studio.sculk.annotation.SculkExperimental

/**
 * The request methods a route can answer. `HEAD` is never registered: every `GET` route answers it
 * with the same status and headers and no body.
 */
@SculkExperimental
public enum class HttpMethod {
    GET,
    HEAD,
    POST,
    PUT,
    PATCH,
    DELETE,
    OPTIONS,
    ;

    /** Whether a request with this method carries a body the server reads. */
    public val hasBody: Boolean get() = this == POST || this == PUT || this == PATCH || this == DELETE

    @SculkExperimental
    public companion object {
        /** The method named exactly [name], upper case as on the wire, or null for any other. */
        public fun of(name: String): HttpMethod? = entries.firstOrNull { it.name == name }
    }
}
