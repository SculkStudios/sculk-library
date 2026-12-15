package docs.pages.guides_placeholders

import docs.given.unreachable
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.identity.Identity
import net.kyori.adventure.pointer.Pointers
import net.kyori.adventure.text.Component
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrNull
import studio.sculk.getOrThrow
import studio.sculk.placeholder.PlaceholderArgument
import studio.sculk.placeholder.PlaceholderChange
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholder.Refresh
import studio.sculk.placeholderapi.PlaceholderApiBridge
import studio.sculk.placeholderapi.placeholderApi
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import studio.sculk.text.Text
import studio.sculk.text.toPlainText
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

/** A test audience with a UUID pointer, as a player has. */
internal class Viewer(val name: String, val uniqueId: UUID = UUID.nameUUIDFromBytes(name.toByteArray())) : Audience {
    private val pointers = Pointers.builder().withStatic(Identity.UUID, uniqueId).build()

    override fun pointers(): Pointers = pointers
}

internal val steve: Viewer get() = unreachable()
internal val alex: Viewer get() = unreachable()
internal val balances: MutableMap<UUID, Double> get() = unreachable()
internal val placeholders: PlaceholderRegistry get() = unreachable()
internal val text: Text get() = unreachable()
internal val executor: FakeExecutor get() = unreachable()
internal val amount: Double get() = unreachable()
internal val clock: FakeClock get() = unreachable()
