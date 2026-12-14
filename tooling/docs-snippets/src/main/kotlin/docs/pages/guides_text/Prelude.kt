package docs.pages.guides_text

import docs.given.unreachable
import studio.sculk.getOrThrow
import studio.sculk.resourcepack.BundledPack
import studio.sculk.text.Text
import studio.sculk.text.TranslationFiles
import studio.sculk.text.send
import java.math.BigDecimal

// What the guide's prose says a plugin already holds.
val visits: Int get() = unreachable()
val balance: BigDecimal get() = unreachable()
val coins: Int get() = unreachable()
val messages: TranslationFiles get() = unreachable()

data class ShopItem(val name: String)

val item: ShopItem get() = unreachable()

val cooldown: kotlin.time.Duration get() = unreachable()
val ban: kotlin.time.Duration get() = unreachable()
val remaining: kotlin.time.Duration get() = unreachable()
val lastSeen: java.time.Instant get() = unreachable()
val now: java.time.Instant get() = unreachable()
val place: Long get() = unreachable()
val level: Int get() = unreachable()
