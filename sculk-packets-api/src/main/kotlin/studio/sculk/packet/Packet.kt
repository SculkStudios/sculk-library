package studio.sculk.packet

import net.kyori.adventure.text.Component
import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/**
 * A packet in the shape Sculk models, the same whichever backend carries it. Only the
 * packets below are modelled; everything else passes through the backend untouched and unseen.
 */
@SculkExperimental
public sealed interface Packet {
    /** The type this packet is observed and guarded under. */
    public val type: PacketType<*>
}

/** A packet the server sends to a client. */
@SculkExperimental
public sealed interface ClientboundPacket : Packet

/** Whether it names an entity, a block or a waypoint by what another world may use for something else. */
internal val ClientboundPacket.isAboutWorld: Boolean
    get() = when (this) {
        is BlockChange, is MultiBlockChange, is SpawnEntity, is EntityMetadata, is TeleportEntity, is DestroyEntities,
        is EntityEquipment, is RotateHead, is RotateEntity,
        -> true

        // Taking a waypoint away means the same in every world.
        is TrackedWaypoint -> action != TrackedWaypoint.Action.UNTRACK

        is PlayerInfoAdd, is PlayerInfoRemove, is PlayerListName, is Toast, is ScoreboardObjective, is DisplayObjective,
        is ScoreboardScore, is ResetScore, is ScoreboardTeam,
        -> false
    }

/** This packet with collections of its own, for one that is sent after its caller may have changed theirs. */
internal fun ClientboundPacket.snapshot(): ClientboundPacket = when (this) {
    is MultiBlockChange -> MultiBlockChange(changes.toMap())
    is DestroyEntities -> DestroyEntities(entityIds.toList())
    is PlayerInfoRemove -> PlayerInfoRemove(uuids.toList())
    is EntityEquipment -> EntityEquipment(entityId, items.toMap())
    is ScoreboardTeam -> copy(entries = entries.toList())
    else -> this
}

/** A packet a client sends to the server. */
@SculkExperimental
public sealed interface ServerboundPacket : Packet

/** A block position in a world. */
@SculkExperimental
public data class BlockPosition(public val x: Int, public val y: Int, public val z: Int) {
    public val chunkX: Int get() = x shr 4
    public val chunkZ: Int get() = z shr 4

    override fun toString(): String = "$x $y $z"
}

/**
 * A block state as Minecraft writes it, such as `minecraft:stone` or `minecraft:oak_stairs[facing=east]`.
 * A state the client receives always lists every property; one written by a plugin may leave
 * properties at their defaults. The backend resolves it against the server's registry when it is
 * sent, so an unknown block fails there, not here.
 */
@SculkExperimental
@JvmInline
public value class PacketBlock(public val state: String) {
    init {
        require(PATTERN.matches(state)) { "A block state is namespaced, like minecraft:stone, but was '$state'." }
    }

    override fun toString(): String = state

    private companion object {
        val PATTERN = Regex("""[a-z0-9_.-]+:[a-z0-9_/.-]+(\[[a-z0-9_]+=[a-z0-9_]+(,[a-z0-9_]+=[a-z0-9_]+)*])?""")
    }
}

/** Where an entity stands and looks, in world coordinates and degrees. */
@SculkExperimental
public data class EntityPosition(
    public val x: Double,
    public val y: Double,
    public val z: Double,
    public val yaw: Float = 0f,
    public val pitch: Float = 0f,
) {
    public val chunkX: Int get() = Math.floorDiv(kotlin.math.floor(x).toInt(), 16)
    public val chunkZ: Int get() = Math.floorDiv(kotlin.math.floor(z).toInt(), 16)
}

/** One block changed on the client. */
@SculkExperimental
public data class BlockChange(public val position: BlockPosition, public val block: PacketBlock) : ClientboundPacket {
    override val type: PacketType<BlockChange> get() = PacketType.BLOCK_CHANGE
}

/**
 * Several blocks changed on the client. Minecraft sends one packet per 16-block section; a packet
 * built here may span sections, and the backend splits it.
 */
@SculkExperimental
public data class MultiBlockChange(public val changes: Map<BlockPosition, PacketBlock>) : ClientboundPacket {
    init {
        require(changes.isNotEmpty()) { "A multi-block change needs at least one block." }
    }

    override val type: PacketType<MultiBlockChange> get() = PacketType.MULTI_BLOCK_CHANGE
}

/** An entity appears on the client; [entityType] is its registry key, such as `minecraft:armor_stand`. */
@SculkExperimental
public data class SpawnEntity(
    public val entityId: Int,
    public val uuid: UUID,
    public val entityType: String,
    public val position: EntityPosition,
    public val headYaw: Float = position.yaw,
    public val data: Int = 0,
) : ClientboundPacket {
    init {
        require(':' in entityType) { "An entity type is namespaced, like minecraft:armor_stand, but was '$entityType'." }
    }

    override val type: PacketType<SpawnEntity> get() = PacketType.SPAWN_ENTITY
}

/** Metadata of an entity: only the fields in [EntityField] are modelled; see [EntityValues]. */
@SculkExperimental
public data class EntityMetadata(public val entityId: Int, public val values: EntityValues) : ClientboundPacket {
    override val type: PacketType<EntityMetadata> get() = PacketType.ENTITY_METADATA
}

/** An entity moves to an absolute position. */
@SculkExperimental
public data class TeleportEntity(public val entityId: Int, public val position: EntityPosition, public val onGround: Boolean = false) :
    ClientboundPacket {
    override val type: PacketType<TeleportEntity> get() = PacketType.TELEPORT_ENTITY
}

/** Entities disappear from the client. */
@SculkExperimental
public data class DestroyEntities(public val entityIds: List<Int>) : ClientboundPacket {
    init {
        require(entityIds.isNotEmpty()) { "Destroying entities needs at least one id." }
    }

    override val type: PacketType<DestroyEntities> get() = PacketType.DESTROY_ENTITIES
}

/**
 * A profile joins the client's player list under [uuid]: a player entity with that UUID is drawn
 * with [name] and the skin in [textures]. With [listed] false the client keeps the entry, and with
 * it the skin, but shows nobody in the tab list. A [listed] entry also carries its tab list
 * [displayName] (the profile name when null) and [latency] in milliseconds, drawn as signal bars, and
 * a non-zero [listOrder] places it, higher first, on 1.21.2 and later clients. Sent again for a UUID
 * the client already has, it updates those fields and keeps the profile, so a new skin needs a
 * [PlayerInfoRemove] first. Sent only; no backend decodes it.
 */
@SculkExperimental
public data class PlayerInfoAdd(
    public val uuid: UUID,
    public val name: String,
    public val textures: ProfileTextures? = null,
    public val listed: Boolean = false,
    public val displayName: Component? = null,
    public val latency: Int = 0,
    public val listOrder: Int = 0,
) : ClientboundPacket {
    init {
        require(name.length <= MAX_NAME) { "A profile name has at most $MAX_NAME characters, but '$name' has ${name.length}." }
        require(latency >= 0) { "A latency is never negative, but was $latency." }
    }

    override val type: PacketType<PlayerInfoAdd> get() = PacketType.PLAYER_INFO_ADD

    @SculkExperimental
    public companion object {
        /** The longest profile name a client reads. */
        public const val MAX_NAME: Int = 16
    }
}

/** A profile's `textures` property: Base64 [value] and, when Mojang signed it, its [signature]. */
@SculkExperimental
public data class ProfileTextures(public val value: String, public val signature: String? = null) {
    override fun toString(): String = "ProfileTextures(${value.take(PREVIEW)}…, signed=${signature != null})"

    private companion object {
        const val PREVIEW = 12
    }
}

/** Profiles leave the client's player list. Sent only. */
@SculkExperimental
public data class PlayerInfoRemove(public val uuids: List<UUID>) : ClientboundPacket {
    init {
        require(uuids.isNotEmpty()) { "Removing profiles needs at least one." }
    }

    override val type: PacketType<PlayerInfoRemove> get() = PacketType.PLAYER_INFO_REMOVE
}

/**
 * An item as the platform holds it, a Bukkit `ItemStack` on Paper, carried through the neutral
 * model untouched. The backend converts it when the packet is sent and throws for anything else. That may be
 * the viewer's next tick, so hand over an item nothing changes any more, such as a clone.
 */
@SculkExperimental
public class PacketItem(public val handle: Any) {
    override fun equals(other: Any?): Boolean = other is PacketItem && other.handle == handle

    override fun hashCode(): Int = handle.hashCode()

    override fun toString(): String = "PacketItem($handle)"
}

/** What an entity wears and holds, as the client draws it; a slot left out keeps what it showed. Sent only. */
@SculkExperimental
public data class EntityEquipment(public val entityId: Int, public val items: Map<Slot, PacketItem>) : ClientboundPacket {
    init {
        require(items.isNotEmpty()) { "An equipment packet needs at least one slot." }
    }

    override val type: PacketType<EntityEquipment> get() = PacketType.ENTITY_EQUIPMENT

    /** The slots a player-shaped entity shows. */
    @SculkExperimental
    public enum class Slot { MAIN_HAND, OFF_HAND, FEET, LEGS, CHEST, HEAD }
}

/** An entity's head turns to [headYaw] degrees; its body follows on the client. Sent only. */
@SculkExperimental
public data class RotateHead(public val entityId: Int, public val headYaw: Float) : ClientboundPacket {
    override val type: PacketType<RotateHead> get() = PacketType.ROTATE_HEAD
}

/** An entity turns to [yaw] and looks up or down to [pitch], in degrees, without moving. Sent only. */
@SculkExperimental
public data class RotateEntity(
    public val entityId: Int,
    public val yaw: Float,
    public val pitch: Float,
    public val onGround: Boolean = true,
) : ClientboundPacket {
    override val type: PacketType<RotateEntity> get() = PacketType.ROTATE_ENTITY
}

/**
 * A command the player typed, without the slash. A [signed] command carries signatures for some of
 * its arguments, which the server checks against the text, so a guard may cancel it but never rewrite it.
 */
@SculkExperimental
public data class ChatCommand(public val command: String, public val signed: Boolean = false) : ServerboundPacket {
    override val type: PacketType<ChatCommand> get() = PacketType.CHAT_COMMAND
}

/** The player attacked or used an entity; [hand] is null for an attack. */
@SculkExperimental
public data class InteractEntity(
    public val entityId: Int,
    public val action: Action,
    public val hand: Hand?,
    public val sneaking: Boolean,
) : ServerboundPacket {
    override val type: PacketType<InteractEntity> get() = PacketType.INTERACT_ENTITY

    /** What the player did to the entity. */
    @SculkExperimental
    public enum class Action {
        /** A left click. */
        ATTACK,

        /** A right click on the entity. */
        INTERACT,

        /** A right click at a point on the entity, sent with [INTERACT] for some entities. */
        INTERACT_AT,
    }

    /** The hand that clicked. */
    @SculkExperimental
    public enum class Hand { MAIN_HAND, OFF_HAND }
}

/** Which way a packet travels. */
@SculkExperimental
public enum class PacketDirection {
    /** Server to client. */
    CLIENTBOUND,

    /** Client to server. */
    SERVERBOUND,
}

/**
 * The type of a modelled packet, the key [Packets.observe] and [Packets.guard] take. A guard may
 * replace a packet only when its type is [rewritable]; the others can be read and cancelled.
 */
@SculkExperimental
public class PacketType<P : Packet> private constructor(
    public val name: String,
    public val direction: PacketDirection,
    public val packetClass: Class<P>,
    public val rewritable: Boolean,
) {
    override fun toString(): String = name

    @SculkExperimental
    public companion object {
        public val BLOCK_CHANGE: PacketType<BlockChange> =
            PacketType("block_change", PacketDirection.CLIENTBOUND, BlockChange::class.java, rewritable = true)
        public val MULTI_BLOCK_CHANGE: PacketType<MultiBlockChange> =
            PacketType("multi_block_change", PacketDirection.CLIENTBOUND, MultiBlockChange::class.java, rewritable = true)
        public val SPAWN_ENTITY: PacketType<SpawnEntity> =
            PacketType("spawn_entity", PacketDirection.CLIENTBOUND, SpawnEntity::class.java, rewritable = false)

        /** Rewriting replaces the modelled fields the packet carried with those left in [EntityMetadata.values]; the rest pass as sent. */
        public val ENTITY_METADATA: PacketType<EntityMetadata> =
            PacketType("entity_metadata", PacketDirection.CLIENTBOUND, EntityMetadata::class.java, rewritable = true)
        public val TELEPORT_ENTITY: PacketType<TeleportEntity> =
            PacketType("teleport_entity", PacketDirection.CLIENTBOUND, TeleportEntity::class.java, rewritable = false)
        public val DESTROY_ENTITIES: PacketType<DestroyEntities> =
            PacketType("destroy_entities", PacketDirection.CLIENTBOUND, DestroyEntities::class.java, rewritable = false)

        /** Rewritable only when the command is not signed. */
        public val CHAT_COMMAND: PacketType<ChatCommand> =
            PacketType("chat_command", PacketDirection.SERVERBOUND, ChatCommand::class.java, rewritable = true)
        public val INTERACT_ENTITY: PacketType<InteractEntity> =
            PacketType("interact_entity", PacketDirection.SERVERBOUND, InteractEntity::class.java, rewritable = false)

        /** Sent only, like every scoreboard type: no backend decodes them, so no handler of them runs. */
        public val SCOREBOARD_OBJECTIVE: PacketType<ScoreboardObjective> =
            PacketType("scoreboard_objective", PacketDirection.CLIENTBOUND, ScoreboardObjective::class.java, rewritable = false)
        public val DISPLAY_OBJECTIVE: PacketType<DisplayObjective> =
            PacketType("display_objective", PacketDirection.CLIENTBOUND, DisplayObjective::class.java, rewritable = false)
        public val SCOREBOARD_SCORE: PacketType<ScoreboardScore> =
            PacketType("scoreboard_score", PacketDirection.CLIENTBOUND, ScoreboardScore::class.java, rewritable = false)
        public val RESET_SCORE: PacketType<ResetScore> =
            PacketType("reset_score", PacketDirection.CLIENTBOUND, ResetScore::class.java, rewritable = false)
        public val SCOREBOARD_TEAM: PacketType<ScoreboardTeam> =
            PacketType("scoreboard_team", PacketDirection.CLIENTBOUND, ScoreboardTeam::class.java, rewritable = false)

        /** Sent only, like the scoreboard types: player-list entries for player-shaped virtual entities. */
        public val PLAYER_INFO_ADD: PacketType<PlayerInfoAdd> =
            PacketType("player_info_add", PacketDirection.CLIENTBOUND, PlayerInfoAdd::class.java, rewritable = false)
        public val PLAYER_INFO_REMOVE: PacketType<PlayerInfoRemove> =
            PacketType("player_info_remove", PacketDirection.CLIENTBOUND, PlayerInfoRemove::class.java, rewritable = false)

        /** Sent only. */
        public val ENTITY_EQUIPMENT: PacketType<EntityEquipment> =
            PacketType("entity_equipment", PacketDirection.CLIENTBOUND, EntityEquipment::class.java, rewritable = false)

        /** Sent only. */
        public val ROTATE_HEAD: PacketType<RotateHead> =
            PacketType("rotate_head", PacketDirection.CLIENTBOUND, RotateHead::class.java, rewritable = false)

        /** Sent only. */
        public val ROTATE_ENTITY: PacketType<RotateEntity> =
            PacketType("rotate_entity", PacketDirection.CLIENTBOUND, RotateEntity::class.java, rewritable = false)

        /** Sent only, from Minecraft 1.21.6; [Packets.canSend] says whether this server and backend can send it. */
        public val TRACKED_WAYPOINT: PacketType<TrackedWaypoint> =
            PacketType("tracked_waypoint", PacketDirection.CLIENTBOUND, TrackedWaypoint::class.java, rewritable = false)

        /** Sent only; [Packets.canSend] says whether the backend can build it. */
        public val TOAST: PacketType<Toast> =
            PacketType("toast", PacketDirection.CLIENTBOUND, Toast::class.java, rewritable = false)

        /** Sent only; [Packets.canSend] says whether the backend can build it. */
        public val PLAYER_LIST_NAME: PacketType<PlayerListName> =
            PacketType("player_list_name", PacketDirection.CLIENTBOUND, PlayerListName::class.java, rewritable = false)

        /**
         * Every type a backend may decode for observers and guards; the scoreboard, player-list, equipment, rotation, waypoint, toast
         * and list-name types are sent only.
         */
        public val ALL: List<PacketType<*>> = listOf(
            BLOCK_CHANGE,
            MULTI_BLOCK_CHANGE,
            SPAWN_ENTITY,
            ENTITY_METADATA,
            TELEPORT_ENTITY,
            DESTROY_ENTITIES,
            CHAT_COMMAND,
            INTERACT_ENTITY,
        )
    }
}
