package studio.sculk.packet

import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/**
 * A packet in the shape Sculk models, the same whichever backend carries it (ADR-0039). Only the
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

        /** Sent only, from Minecraft 1.21.6; [Packets.canSend] says whether this server and backend can send it. */
        public val TRACKED_WAYPOINT: PacketType<TrackedWaypoint> =
            PacketType("tracked_waypoint", PacketDirection.CLIENTBOUND, TrackedWaypoint::class.java, rewritable = false)

        /** Every type a backend may decode for observers and guards; the scoreboard and waypoint types are sent only. */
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
