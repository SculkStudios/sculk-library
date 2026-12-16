package studio.sculk.packet

import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.WorldKey
import java.util.UUID

/**
 * Entities that exist only on chosen clients: the server never ticks, saves or tracks them, other
 * plugins never see them, and no chunk keeps them loaded. Each takes an id from the server's own
 * counter, so it never collides with a real entity, and gives it up when it closes.
 *
 * A viewer sees an entity while they are in its world. When the server sends them a chunk, the
 * entities standing in it are sent again, because a chunk replaces everything the client had
 * there: so they reappear after a far teleport, a respawn or a trip to another world. A viewer who
 * leaves the server stops being one.
 *
 * Thread-safe: every call returns at once. A viewer is sent everything on their own thread, where they
 * cannot change worlds meanwhile: at once when the caller owns them, otherwise by their next tick, and
 * always in the order of the calls. [Packets.send] to that viewer keeps its place in that order. A
 * packet the backend cannot build or send is logged.
 */
@SculkExperimental
public interface VirtualEntities : SculkHandle {
    /** The entities spawned here and not closed. */
    public val all: Collection<VirtualEntity>

    /**
     * Creates an entity of [entityType] (a registry key such as `minecraft:text_display`) at
     * [position] in [world], with [values], shown to [viewers]. Throws [IllegalArgumentException]
     * when [values] sets a display field on another type or a player field on anything but a player
     * or mannequin, and [IllegalStateException] once this scope has closed. A `minecraft:player`
     * is drawn only by a client that has a [PlayerInfoAdd] for its [VirtualEntity.uuid]: send one
     * before showing it, and a [PlayerInfoRemove] after hiding it.
     */
    public fun spawn(
        entityType: String,
        world: WorldKey,
        position: EntityPosition,
        values: EntityValues = EntityValues.EMPTY,
        viewers: Collection<UUID> = emptyList(),
    ): VirtualEntity

    /**
     * The entity here with [entityId], or null. From Minecraft 26.2 ids are per world, so with entities in more
     * than one world this may be any of those with the id: give the world then.
     */
    public fun byId(entityId: Int): VirtualEntity?

    /** The entity here with [entityId] in [world], or null. */
    public fun byId(world: WorldKey, entityId: Int): VirtualEntity? = all.firstOrNull { it.entityId == entityId && it.world == world }

    /** Destroys every entity here on every viewer's client and releases their ids. */
    override fun close()
}

/** One client-only entity. Closing destroys it for every viewer; closing twice does nothing. */
@SculkExperimental
public interface VirtualEntity : SculkHandle {
    /** The id clients know it by, from the server's counter. */
    public val entityId: Int
    public val uuid: UUID
    public val entityType: String
    public val world: WorldKey
    public val position: EntityPosition

    /** Every field set so far. */
    public val values: EntityValues

    /** Who it is shown to. */
    public val viewers: Set<UUID>

    public val isClosed: Boolean

    /** Shows it to [viewer] while they are in its world; false when they already saw it. */
    public fun show(viewer: UUID): Boolean

    /** Stops showing it to [viewer], destroying it on their client when they are in its world; false when it was not shown to them. */
    public fun hide(viewer: UUID): Boolean

    /** Moves it within its world, for every viewer. */
    public fun move(position: EntityPosition)

    /** Sets the fields [values] has, keeps the others, and sends the change to every viewer. */
    public fun update(values: EntityValues)

    /** Puts [items] on it, keeps the other slots, and sends them to every viewer, now and whenever it is sent again. */
    @SculkInternal
    public fun equip(items: Map<EntityEquipment.Slot, PacketItem>)

    /**
     * Calls [handler] when a viewer attacks or uses this entity, on that viewer's own entity context,
     * where their player may be touched. The client's packet never reaches the server. Replaces an
     * earlier handler. A vanilla right click that arrives as [InteractEntity.Action.INTERACT_AT] and
     * then [InteractEntity.Action.INTERACT] within a tick calls it once, with the first action.
     *
     * Clicks are limited per viewer before anything is scheduled: about twenty a second, one waiting
     * at a time for each entity, the rest dropped, and a viewer who floods far past that is kicked.
     * With [checkReach], a click from farther than the viewer's entity interaction range (plus the
     * tolerance the server gives real entities, measured to a player-sized box) is dropped; turn it
     * off for an entity whose hitbox is larger than a player's, or one meant to be clicked from afar.
     */
    public fun onClick(checkReach: Boolean = true, handler: (VirtualClick) -> Unit)
}

/** A viewer clicked a [VirtualEntity]. */
@SculkExperimental
public class VirtualClick(
    public val viewer: UUID,
    public val entity: VirtualEntity,
    public val action: InteractEntity.Action,
    public val hand: InteractEntity.Hand?,
    public val sneaking: Boolean,
) {
    override fun toString(): String = "VirtualClick($viewer, ${entity.entityId}, $action, $hand, sneaking=$sneaking)"
}

/**
 * Blocks that differ from the world for chosen viewers, and stay different: when the server updates
 * one of these positions or sends its chunk again, the viewer gets the client block back. Paper's
 * `sendBlockChange` alone is overwritten by the next update.
 *
 * Thread-safe: every call returns at once, and a viewer is sent their blocks on their own thread, as
 * [VirtualEntities] sends entities. Closing restores the real blocks for every viewer.
 */
@SculkExperimental
public interface ClientBlocks : SculkHandle {
    /** Shows [block] at [position] in [world] to [viewer] until cleared. */
    public fun set(viewer: UUID, world: WorldKey, position: BlockPosition, block: PacketBlock)

    /** Shows every block in [blocks] to [viewer], in one packet per section. */
    public fun set(viewer: UUID, world: WorldKey, blocks: Map<BlockPosition, PacketBlock>)

    /** The client block [viewer] sees at [position] in [world], or null for the real one. */
    public fun find(viewer: UUID, world: WorldKey, position: BlockPosition): PacketBlock?

    /** Restores the real block at [position] for [viewer], read on the region that owns it; false when there was no client block. */
    public fun clear(viewer: UUID, world: WorldKey, position: BlockPosition): Boolean

    /** Restores every real block [viewer] sees differently in [world]. */
    public fun clear(viewer: UUID, world: WorldKey)

    /** Restores every real block for every viewer and stops. */
    override fun close()
}
