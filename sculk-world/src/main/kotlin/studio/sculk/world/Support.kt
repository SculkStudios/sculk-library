package studio.sculk.world

import net.kyori.adventure.key.InvalidKeyException
import net.kyori.adventure.key.Key
import org.bukkit.Bukkit
import studio.sculk.execution.WrongContextException
import studio.sculk.paper.PaperProbes

/** Throws [WrongContextException] unless the caller is on the global region, the main thread on Paper. */
internal fun requireGlobal(what: String) {
    if (Bukkit.isGlobalTickThread()) return
    throw WrongContextException(
        what,
        "the global region (the main thread on Paper); call the suspending variant, or wrap the call in withGlobal",
    )
}

/** Whether the server has the class [name]; probed without initialising it. */
internal fun classExists(name: String): Boolean = PaperProbes.classExists(name)

/** [text] as a key, `minecraft:` when it has no namespace, or null when it is not a valid key. */
internal fun keyOrNull(text: String): Key? = try {
    Key.key(text)
} catch (invalid: InvalidKeyException) {
    null
}

/** How many whole numbers lie from [min] to [max], both included; widened first, as the span of two ints can exceed an int. */
internal fun span(min: Int, max: Int): Long = max.toLong() - min + 1

/** [a] times [b], both at least 1, or [Long.MAX_VALUE] when that does not fit. */
internal fun saturatedProduct(a: Long, b: Long): Long = if (a > Long.MAX_VALUE / b) Long.MAX_VALUE else a * b
