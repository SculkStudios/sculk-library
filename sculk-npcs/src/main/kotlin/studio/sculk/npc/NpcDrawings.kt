package studio.sculk.npc

import net.kyori.adventure.text.Component
import org.bukkit.Location
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/**
 * What [Npcs] cannot do with mannequins alone, done another way: drawing NPCs on servers without
 * mannequins, and giving a mannequin's name per viewer. `sculk-npcs-packets` draws both
 * with packets; `sculk-npcs` itself sends none. Thread-safe.
 */
@SculkExperimental
public interface NpcDrawings {
    /** Whether NPCs are drawn even where mannequins exist; otherwise only where they do not. */
    public val replacesMannequins: Boolean

    /**
     * Starts drawing [npc], which has no entity, for the players near it. Called once, from any
     * thread; it must return at once and send nothing from the caller's thread that touches the world.
     */
    public fun draw(npc: DrawnNpc): NpcDrawing

    /**
     * Gives each viewer of the mannequin [entity] the name [npc] renders for them. Called once, on
     * the mannequin's own thread, right after it entered the world.
     */
    public fun nameMannequin(npc: DrawnNpc, entity: LivingEntity): NpcDrawing
}

/** One NPC drawn by an [NpcDrawings]. Closing removes it from every client; closing twice does nothing. */
@SculkExperimental
public interface NpcDrawing : SculkHandle {
    /** Shows the `textures` property [value] signed by [signature], found after the drawing started. Any thread. */
    public fun skin(value: String, signature: String?)

    /** Renders every current viewer's name again, each on that viewer's thread. Any thread. */
    public fun refreshNames()
}

/**
 * An NPC as [Npcs] rendered it, for an [NpcDrawings]: everything a client needs, with names and
 * descriptions already rendered from their trusted templates.
 */
@SculkExperimental
public class DrawnNpc internal constructor(
    /** The NPC's id, the same as [Npc.id]. */
    public val id: UUID,
    location: Location,
    public val spec: NpcSpec,
    /** The name every viewer sees, unless [NpcSpec.nameFor] gives each their own; null for none. */
    public val name: Component?,
    /** The line under the name, or null for none. */
    public val description: Component?,
    /** The `textures` property known when spawning, or null until [NpcDrawing.skin] or for the default skin. */
    public val skinValue: String?,
    public val skinSignature: String?,
    equipment: Map<NpcSlot, ItemStack>,
    private val names: (Player) -> Component?,
    private val clicks: (Player, NpcClick.Button) -> Unit,
) {
    private val at = location.clone()
    private val items = equipment.mapValues { (_, item) -> item.clone() }

    /** Where the NPC stands and faces; a copy each call. */
    public val location: Location get() = at.clone()

    /** The items the NPC shows, copies each call. */
    public val equipment: Map<NpcSlot, ItemStack> get() = items.mapValues { (_, item) -> item.clone() }

    /** Whether each viewer gets their own name from [nameFor]. */
    public val namesPerViewer: Boolean get() = spec.nameFor != null

    /**
     * The name [viewer] sees: their own when the spec has [NpcSpec.nameFor], otherwise [name]. Call
     * on [viewer]'s own thread, where the spec's function may read them. A failing function is
     * logged and shows [name]. Null when the NPC shows no name.
     */
    public fun nameFor(viewer: Player): Component? = names(viewer)

    /** [player] clicked the NPC with [button]. Call on [player]'s own thread; the spec's handler runs there. */
    public fun click(player: Player, button: NpcClick.Button) {
        clicks(player, button)
    }

    override fun toString(): String = "DrawnNpc($id, ${spec.name?.template})"
}
