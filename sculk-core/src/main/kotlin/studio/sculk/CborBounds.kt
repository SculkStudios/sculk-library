package studio.sculk

import studio.sculk.annotation.SculkInternal

/**
 * A structural check of CBOR from outside the process, run before kotlinx-serialization decodes it. The decoder sizes a
 * collection or string by the length its header declares, so five bytes declaring 2^31 elements throw
 * [OutOfMemoryError]; this refuses any length that cannot fit in the bytes that follow, and nesting deeper than
 * [MAX_DEPTH], so what the decoder allocates stays proportional to the input.
 */
@SculkInternal
public object CborBounds {
    /** The deepest nesting of arrays, maps, tags and indefinite strings accepted. */
    public const val MAX_DEPTH: Int = 64

    private const val INDEFINITE = -1L
    private const val BREAK = 0xFF

    /** Whether the first CBOR item in [bytes] is complete, every length it declares fits, and it nests at most [MAX_DEPTH]. */
    public fun fits(bytes: ByteArray): Boolean {
        // Items still expected at each open level; the walk is iterative, so hostile nesting cannot overflow the stack.
        val expected = LongArray(MAX_DEPTH + 1)
        expected[0] = 1
        var depth = 0
        var at = 0
        while (depth >= 0) {
            if (expected[depth] == 0L) {
                depth--
                continue
            }
            if (at >= bytes.size) return false
            val initial = bytes[at++].toInt() and 0xFF
            if (initial == BREAK) {
                if (expected[depth] != INDEFINITE) return false
                depth--
                continue
            }
            if (expected[depth] != INDEFINITE) expected[depth]--
            val major = initial ushr 5
            val info = initial and 0x1F
            val width = when (info) {
                in 0..23 -> 0
                24 -> 1
                25 -> 2
                26 -> 4
                27 -> 8
                31 -> if (major in 2..5) 0 else return false
                else -> return false
            }
            if (bytes.size - at < width) return false
            var argument = if (width == 0) info.toLong() else 0L
            repeat(width) { argument = (argument shl 8) or (bytes[at++].toLong() and 0xFF) }
            val remaining = (bytes.size - at).toLong()
            // A negative argument is an eight-byte length above Long.MAX_VALUE, which never fits.
            val opens = when {
                info == 31 -> INDEFINITE

                major == 2 || major == 3 -> {
                    if (argument !in 0..remaining) return false
                    at += argument.toInt()
                    0L
                }

                major == 4 -> if (argument in 0..remaining) argument else return false

                major == 5 -> if (argument in 0..remaining / 2) argument * 2 else return false

                major == 6 -> 1L

                else -> 0L
            }
            if (opens != 0L) {
                if (depth == MAX_DEPTH) return false
                expected[++depth] = opens
            }
        }
        return true
    }
}
