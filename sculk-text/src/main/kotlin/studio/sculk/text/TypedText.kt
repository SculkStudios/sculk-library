package studio.sculk.text

import studio.sculk.annotation.SculkInternal

/** Text a player's client sent, made safe to show: the client may send anything, whatever its own text box allows. */
@SculkInternal
public object TypedText {
    /**
     * [raw] without control characters, the `§` formatting sign or lone surrogates: the client would
     * obey a `§` inside plain text, and the others break lines or rendering. Line breaks stay when
     * [multiline] is set.
     */
    public fun clean(raw: String, multiline: Boolean = false): String {
        val out = StringBuilder(raw.length)
        var index = 0
        while (index < raw.length) {
            val char = raw[index]
            when {
                char.isHighSurrogate() && index + 1 < raw.length && raw[index + 1].isLowSurrogate() -> {
                    out.append(char).append(raw[index + 1])
                    index++
                }

                char == '\n' && multiline -> out.append(char)

                char.isSurrogate() || char.isISOControl() || char == '§' -> {}

                else -> out.append(char)
            }
            index++
        }
        return out.toString()
    }
}
