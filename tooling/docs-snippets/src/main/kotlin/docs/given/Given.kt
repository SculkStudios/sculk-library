package docs.given

import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import studio.sculk.paper.PaperRuntime
import java.nio.file.Path

// The names a docs fragment may use without declaring them. Snippets are compiled, never run.

/** The plugin's runtime, as `sculk` inside a SculkPaperPlugin. */
internal val sculk: PaperRuntime get() = unreachable()

/** The plugin's data folder, as `dataPath` inside a SculkPaperPlugin. */
internal val dataPath: Path get() = unreachable()

internal val player: Player get() = unreachable()

internal val entity: Entity get() = unreachable()

internal val location: Location get() = unreachable()

internal fun unreachable(): Nothing = error("Docs snippets are compiled, not run.")

/** A value of any type, for constructor arguments, where a Nothing argument would make the rest unreachable. */
internal fun <T> stub(): T = unreachable()

/** A Velocity plugin, for fences marked `host=ProxyPlugin` or a Velocity page's `SnippetHost`. */
internal abstract class ProxyPlugin : studio.sculk.velocity.SculkVelocityPlugin(stub(), stub(), stub(), stub())
