package studio.sculk.network

import kotlinx.serialization.KSerializer
import studio.sculk.annotation.SculkExperimental

/**
 * A one-way message every node agrees on: [id] names it on the wire and [serializer] encodes it as
 * CBOR. Declare each type once, as a top-level value shared by the plugins on both ends. Adding a
 * field with a default keeps old and new nodes compatible; unknown fields are ignored.
 *
 * [id] is a lower-case namespaced key such as `myplugin:announce`, at most 64 characters; anything
 * else throws [IllegalArgumentException].
 */
@SculkExperimental
public class MessageType<T : Any>(public val id: String, public val serializer: KSerializer<T>) {
    init {
        requireTypeId(id)
    }

    override fun toString(): String = "MessageType($id)"
}

/**
 * A request answered by one node: [id] names it on the wire, [request] and [response] encode the
 * two directions as CBOR. The same naming and compatibility rules as [MessageType] apply.
 */
@SculkExperimental
public class RequestType<Q : Any, R : Any>(
    public val id: String,
    public val request: KSerializer<Q>,
    public val response: KSerializer<R>,
) {
    init {
        requireTypeId(id)
    }

    override fun toString(): String = "RequestType($id)"
}

private val TYPE_ID = Regex("""[a-z0-9_.-]+:[a-z0-9/._-]+""")

private fun requireTypeId(id: String) {
    require(TYPE_ID.matches(id) && id.length <= 64) {
        "A message type id is a lower-case namespaced key of at most 64 characters, not '$id'."
    }
}
