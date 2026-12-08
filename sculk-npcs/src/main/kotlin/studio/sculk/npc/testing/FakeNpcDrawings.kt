package studio.sculk.npc.testing

import org.bukkit.entity.LivingEntity
import studio.sculk.annotation.SculkExperimental
import studio.sculk.npc.DrawnNpc
import studio.sculk.npc.NpcDrawing
import studio.sculk.npc.NpcDrawings
import java.util.concurrent.CopyOnWriteArrayList

/**
 * An [NpcDrawings] that sends nothing and keeps every NPC it was asked to draw, for tests of what
 * `Npcs` hands a drawing and of an NPC's click handlers: `drawings.drawn.single().click(player, RIGHT)`
 * runs the spec's handler as a click from a client would. Thread-safe.
 */
@SculkExperimental
public class FakeNpcDrawings(override val replacesMannequins: Boolean = false) : NpcDrawings {
    private val all = CopyOnWriteArrayList<FakeNpcDrawing>()

    /** Every NPC drawn without an entity, in order, open or closed. */
    public val drawn: List<DrawnNpc> get() = all.filter { it.entity == null }.map { it.npc }

    /** Every drawing made, for NPCs drawn and mannequins named, in order. */
    public val drawings: List<FakeNpcDrawing> get() = all.toList()

    override fun draw(npc: DrawnNpc): NpcDrawing = FakeNpcDrawing(npc, null).also(all::add)

    override fun nameMannequin(npc: DrawnNpc, entity: LivingEntity): NpcDrawing = FakeNpcDrawing(npc, entity).also(all::add)
}

/** One drawing a [FakeNpcDrawings] made: what it was asked to show, and whether it was closed. */
@SculkExperimental
public class FakeNpcDrawing internal constructor(
    public val npc: DrawnNpc,
    /** The mannequin whose names it gives, or null for an NPC drawn without an entity. */
    public val entity: LivingEntity?,
) : NpcDrawing {
    /** The `textures` properties shown after the drawing started, value and signature, in order. */
    public val skins: List<Pair<String, String?>> get() = shownSkins.toList()

    /** How often every viewer's name was asked to render again. */
    @Volatile public var nameRefreshes: Int = 0
        private set

    @Volatile public var isClosed: Boolean = false
        private set

    private val shownSkins = CopyOnWriteArrayList<Pair<String, String?>>()

    override fun skin(value: String, signature: String?) {
        shownSkins += value to signature
    }

    @Synchronized
    override fun refreshNames() {
        nameRefreshes++
    }

    override fun close() {
        isClosed = true
    }

    override fun toString(): String = "FakeNpcDrawing(${npc.id}, closed=$isClosed)"
}
