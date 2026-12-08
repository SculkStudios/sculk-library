package studio.sculk.bench

import net.kyori.adventure.identity.Identity
import net.kyori.adventure.pointer.Pointer
import net.kyori.adventure.text.minimessage.Context
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.entity.Player
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholder.Refresh
import studio.sculk.testkit.FakeRuntime
import java.lang.reflect.Proxy
import java.util.Optional
import java.util.UUID

/**
 * A player for code that only reads its identity: its id, name and Adventure pointers. Anything else
 * fails, so a benchmark that starts touching the world is caught rather than measured.
 */
internal fun benchPlayer(index: Int): Player {
    val id = UUID(0L, index.toLong())
    val name = "Viewer$index"
    return Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { proxy, method, args ->
        when (method.name) {
            "getUniqueId" -> id
            "getName" -> name
            "getOrDefault" -> pointer(args[0] as Pointer<*>, id, name) ?: args[1]
            "get" -> Optional.ofNullable(pointer(args[0] as Pointer<*>, id, name))
            "hashCode" -> id.hashCode()
            "equals" -> proxy === args?.get(0)
            "toString" -> "BenchPlayer($name)"
            else -> throw UnsupportedOperationException("a benchmark player has no ${method.name}")
        }
    } as Player
}

private fun pointer(pointer: Pointer<*>, id: UUID, name: String): Any? = when (pointer) {
    Identity.UUID -> id
    Identity.NAME -> name
    else -> null
}

/**
 * A running runtime with the placeholders the benchmarks render: `bench_online` and `bench_tick`
 * for everyone, `bench_coins` and `bench_name` per player.
 */
internal class BenchPlaceholders {
    val runtime = FakeRuntime().apply { start() }
    val registry = PlaceholderRegistry(runtime.scope)

    @Volatile var tick = 0L

    val online = registry.global("bench:online", Refresh.UntilInvalidated) { 87 }
    val ticks = registry.global("bench:tick", Refresh.Live) { tick }
    val coins = registry.audience("bench:coins", Refresh.Live) { uniqueId?.leastSignificantBits?.times(125) }
    val name = registry.audience("bench:name", Refresh.Live) { audience.getOrDefault(Identity.NAME, null) }

    fun close() = runtime.close()
}

/** Records which tags a render resolved, as the HUD and scene drivers do to know what a change redraws. */
internal class RecordingResolver(private val delegate: TagResolver, private val used: MutableSet<String>) : TagResolver {
    override fun resolve(name: String, arguments: ArgumentQueue, context: Context): Tag? =
        delegate.resolve(name, arguments, context).also { if (it != null) used += name }

    override fun has(name: String): Boolean = delegate.has(name)
}

/**
 * The MiniMessage a benchmark's `Text` parses with: the stock instance, which Sculk compiles templates for, or an
 * equal one built apart, with which every render parses in full.
 */
internal fun miniMessage(templates: String): MiniMessage = when (templates) {
    "compiled" -> MiniMessage.miniMessage()
    "parsed" -> MiniMessage.builder().build()
    else -> error("unknown templates mode $templates")
}
