package consumer

import kotlinx.serialization.Serializable
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.config.SculkConfig
import studio.sculk.fold
import studio.sculk.map
import java.nio.file.Path

// Inline and reified Sculk functions are inlined by this compiler, so their bodies must be readable to it too.
@Serializable
data class Settings(val greeting: String = "hello", val radius: Int = 8)

fun describe(path: Path): String = SculkConfig.load<Settings>(path)
    .map { it.value.greeting }
    .fold(onSuccess = { "loaded $it" }, onFailure = { failure: SculkFailure -> failure.describe() })

fun exhaustive(result: SculkResult<Int>): Int = when (result) {
    is SculkResult.Success -> result.value
    is SculkFailure -> -1
}
