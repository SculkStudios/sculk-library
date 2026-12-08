package studio.sculk.chat

import net.kyori.adventure.key.Key
import net.kyori.adventure.text.event.ClickCallback
import net.kyori.adventure.text.event.ClickEvent
import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.plugin.IllegalPluginAccessException
import org.bukkit.plugin.Plugin
import studio.sculk.ResourceScope
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.SculkScope
import studio.sculk.paper.PaperRuntime
import studio.sculk.text.CallbackClick
import studio.sculk.text.CallbackOptions
import studio.sculk.text.CallbackRegistry
import studio.sculk.text.ClickCallbacks
import studio.sculk.text.ClickContext
import studio.sculk.text.ClickOutcome
import java.lang.ref.WeakReference
import java.util.logging.Level
import kotlin.time.toJavaDuration

/** Builds and routes keyed custom clicks where the server has them (Paper 1.21.7 and later). Not API. */
@SculkInternal
public interface CustomClickAdapter {
    /** A custom click carrying [key]; `Any` because Adventure 5 made `ClickEvent` generic. */
    public fun click(key: Key): Any

    /** Reports every custom click a player in the game sends, on whatever thread Paper fires it, until closed. */
    public fun listen(plugin: Plugin, handler: (Player, Key) -> Unit): AutoCloseable
}

/**
 * [ClickCallbacks] on Paper, Folia and Canvas for the plugin [runtime] belongs to. Callbacks run on
 * the clicking player's own thread and end with their scope, with [scope], or when the plugin disables.
 *
 * From Paper 1.21.7 a callback click is a keyed custom click that this object's own listener routes,
 * so nothing of the plugin stays referenced by Paper once its callbacks end. On 1.21.4, which has no
 * custom clicks, it is Adventure's `ClickCallback`: Paper holds that small shim until the callback's
 * lifetime passes, at most [CallbackOptions.MAX_LIFETIME], though it runs nothing once the callback
 * ended. Either way the id travels through the client, so every press is checked here against the
 * callback's player, permission, uses and lifetime before anything runs.
 */
@SculkExperimental
public class PaperClickCallbacks(runtime: PaperRuntime, scope: SculkScope = runtime.scope) : ClickCallbacks {
    private val plugin = runtime.plugin
    private val adapter = CustomClicks.adapter
    private val namespace = NamespacedKey(plugin, PREFIX).namespace()
    private val registry = CallbackRegistry({ runtime.clock.monotonicNanos() }, ::clickFor)
    private val owner = scope.child("click-callbacks")

    init {
        adapter?.let { custom ->
            val listening = custom.listen(plugin) { player, key ->
                if (key.namespace() == namespace && key.value().startsWith("$PREFIX/")) press(key.value().removePrefix("$PREFIX/"), player)
            }
            owner.resources.own(listening)
        }
        owner.resources.onClose { registry.clear() }
    }

    /** Whether callback clicks route through keyed custom clicks (1.21.7+) rather than Adventure's callback command. */
    public val keyed: Boolean get() = adapter != null

    override fun create(scope: ResourceScope, options: CallbackOptions, action: (ClickContext) -> Unit): CallbackClick =
        registry.create(scope, options, action)

    /** Checks a press of callback [id] by [player] and runs it on their thread if allowed. */
    internal fun press(id: String, player: Player): ClickOutcome =
        registry.press(id, player.uniqueId, player, player::hasPermission) { run ->
            onPlayer(player) {
                try {
                    run()
                } catch (failure: Exception) {
                    plugin.logger.log(Level.SEVERE, "A click callback failed for ${player.name}", failure)
                }
            }
        }

    private fun clickFor(id: String, options: CallbackOptions): Any {
        adapter?.let { return it.click(Key.key(namespace, "$PREFIX/$id")) }
        // Paper keeps this shim until the lifetime passes; it holds this object only weakly and counts no uses itself.
        val self = WeakReference(this)
        val shim = ClickCallback<net.kyori.adventure.audience.Audience> { audience ->
            val player = audience as? Player
            if (player != null) self.get()?.press(id, player)
        }
        val paperOptions = ClickCallback.Options.builder().uses(
            ClickCallback.UNLIMITED_USES,
        ).lifetime(options.lifetime.toJavaDuration()).build()
        return ClickEvent.callback(shim, paperOptions)
    }

    // A press can arrive after the plugin disabled, when scheduling throws; there is nothing left to run.
    private fun onPlayer(player: Player, action: () -> Unit) {
        try {
            if (Bukkit.isOwnedByCurrentRegion(player)) action() else player.scheduler.run(plugin, { action() }, null)
        } catch (_: IllegalPluginAccessException) {
            return
        }
    }

    private companion object {
        const val PREFIX = "sculk-click"
    }
}

internal object CustomClicks {
    private const val ADAPTER = "studio.sculk.chat.adapter.PaperCustomClicks"

    // Probed once: custom clicks exist from Paper 1.21.7, and the adapter is compiled against the newest anchor.
    val adapter: CustomClickAdapter? by lazy {
        val loader = CustomClicks::class.java.classLoader
        if (runCatching { Class.forName("io.papermc.paper.event.player.PlayerCustomClickEvent", false, loader) }.isFailure) {
            null
        } else {
            Class.forName(ADAPTER, true, loader).getDeclaredConstructor().newInstance() as CustomClickAdapter
        }
    }
}
