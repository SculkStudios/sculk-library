package studio.sculk.discord

import studio.sculk.annotation.SculkExperimental

/** A Discord id: a user, channel, guild, role, message, application or SKU. Printed unsigned, as Discord prints it. */
@SculkExperimental
@JvmInline
public value class Snowflake(public val raw: Long) {
    override fun toString(): String = java.lang.Long.toUnsignedString(raw)

    @SculkExperimental
    public companion object {
        /** The id written in [text], or null when it is not an unsigned 64-bit decimal number. */
        public fun parseOrNull(text: String): Snowflake? {
            if (text.isEmpty() || text.length > 20 || text.any { it !in '0'..'9' }) return null
            return text.toULongOrNull()?.let { Snowflake(it.toLong()) }
        }
    }
}
