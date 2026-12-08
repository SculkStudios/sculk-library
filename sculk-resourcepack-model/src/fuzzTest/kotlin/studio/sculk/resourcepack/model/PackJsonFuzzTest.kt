package studio.sculk.resourcepack.model

import com.code_intelligence.jazzer.junit.FuzzTest
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.fuzz.withinBudget

class PackJsonFuzzTest {
    @FuzzTest
    fun `pack json reads and writes back the same, or fails as invalid`(input: ByteArray) {
        when (val parsed = withinBudget { JsonValue.parse(input) }) {
            is SculkFailure -> check(parsed is SculkFailure.InvalidInput) { "Refused with $parsed instead of invalid input." }

            is SculkResult.Success -> {
                for (pretty in listOf(true, false)) {
                    val written = parsed.value.toJson(pretty)
                    val reread = JsonValue.parse(written)
                    check(reread is SculkResult.Success && reread.value == parsed.value) {
                        "'$written' does not read back as it was written."
                    }
                }
            }
        }
    }

    @FuzzTest
    fun `glyph manifests and ids read back the same, or fail as invalid`(input: ByteArray) {
        val text = String(input, Charsets.UTF_8)
        withinBudget {
            when (val manifest = GlyphManifest.parse(text)) {
                is SculkFailure -> check(manifest is SculkFailure.InvalidInput) { "Refused with $manifest instead of invalid input." }

                is SculkResult.Success -> {
                    val again = GlyphManifest.parse(manifest.value.toJsonValue().toJson())
                    check(again is SculkResult.Success && again.value.toJsonValue() == manifest.value.toJsonValue())
                }
            }
            when (val id = ResourceId.parse(text)) {
                is SculkFailure -> check(id is SculkFailure.InvalidInput)

                is SculkResult.Success -> check(
                    ResourceId.parse(id.value.toString()).let {
                        it is SculkResult.Success &&
                            it.value == id.value
                    },
                )
            }
        }
    }
}
