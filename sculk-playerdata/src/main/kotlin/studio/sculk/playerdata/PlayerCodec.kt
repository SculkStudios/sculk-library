package studio.sculk.playerdata

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/** Turns a profile into the text a [PlayerStore] keeps, and back. */
@SculkExperimental
public interface PlayerCodec<T : Any> {
    /** [profile] as text. Fails when it cannot be written, such as a `Double` that is NaN in JSON. */
    public fun encode(profile: T): SculkResult<String>

    /** The profile [text] holds. Fails with [SculkFailure.InvalidInput] when it is not one. */
    public fun decode(text: String): SculkResult<T>

    @SculkExperimental
    public companion object {
        /**
         * JSON through [serializer]. Unknown keys are ignored and missing ones take the property's
         * default, so a property added with a default, or one removed, needs no migration; a property
         * added without a default makes every older profile fail to decode.
         */
        public fun <T : Any> json(serializer: KSerializer<T>): PlayerCodec<T> = JsonCodec(serializer)
    }
}

private class JsonCodec<T : Any>(private val serializer: KSerializer<T>) : PlayerCodec<T> {
    private val type = serializer.descriptor.serialName

    // SerializationException is an IllegalArgumentException, as is every value the format refuses.
    override fun encode(profile: T): SculkResult<String> = try {
        SculkResult.success(JSON.encodeToString(serializer, profile))
    } catch (failure: IllegalArgumentException) {
        SculkFailure.InvalidInput(type, "a profile JSON can hold", failure.message ?: "an unwritable value")
    }

    override fun decode(text: String): SculkResult<T> = try {
        SculkResult.success(JSON.decodeFromString(serializer, text))
    } catch (failure: IllegalArgumentException) {
        SculkFailure.InvalidInput(type, "a saved profile", failure.message ?: "unreadable JSON")
    }

    private companion object {
        val JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
