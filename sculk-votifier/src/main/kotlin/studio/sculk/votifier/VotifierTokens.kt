package studio.sculk.votifier

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import java.util.Locale

/**
 * The v2 tokens by service name, matched without regard to case, since list operators type the names
 * by hand. A name with no token of its own is checked against [VoteReceiverSettings.DEFAULT_SERVICE]'s.
 * Immutable.
 */
internal class VotifierTokens private constructor(private val byName: Map<String, Secret>) {
    /** Whether any token belongs to a named service rather than the default one. */
    val hasServiceTokens: Boolean = byName.keys.any { it != DEFAULT_KEY }

    /** The token for [service], or the default one, calling [onFallback] with the name, or null when there is neither. */
    fun find(service: String, onFallback: (String) -> Unit = {}): Secret? {
        byName[key(service)]?.let { return it }
        val fallback = byName[DEFAULT_KEY] ?: return null
        onFallback(service)
        return fallback
    }

    companion object {
        private val DEFAULT_KEY = key(VoteReceiverSettings.DEFAULT_SERVICE)

        fun key(service: String): String = service.lowercase(Locale.ROOT)

        /** The tokens of [tokens], or a failure when two of its names differ only by case and so would match the same lists. */
        fun of(tokens: Map<String, Secret>): SculkResult<VotifierTokens> {
            val clash = tokens.keys.groupBy(::key).values.firstOrNull { it.size > 1 }
            if (clash != null) {
                return SculkFailure.InvalidInput(
                    location = "vote receiver tokens",
                    expected = "service names that differ by more than case",
                    received = clash.sorted().joinToString(" and ") { "'$it'" },
                    hint = "Service names match without regard to case; keep one of them.",
                )
            }
            return SculkResult.Success(VotifierTokens(tokens.mapKeys { (name, _) -> key(name) }))
        }
    }
}
