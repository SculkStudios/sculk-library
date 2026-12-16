package studio.sculk.packet.packetevents

import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.event.PacketListener
import com.github.retrooper.packetevents.event.PacketListenerPriority
import com.github.retrooper.packetevents.event.PacketReceiveEvent
import com.github.retrooper.packetevents.event.PacketSendEvent
import com.github.retrooper.packetevents.event.ProtocolPacketEvent
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper
import com.github.retrooper.packetevents.protocol.ConnectionState
import com.github.retrooper.packetevents.protocol.advancements.Advancement
import com.github.retrooper.packetevents.protocol.advancements.AdvancementDisplay
import com.github.retrooper.packetevents.protocol.advancements.AdvancementHolder
import com.github.retrooper.packetevents.protocol.advancements.AdvancementProgress
import com.github.retrooper.packetevents.protocol.advancements.AdvancementType
import com.github.retrooper.packetevents.protocol.entity.data.EntityData
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes
import com.github.retrooper.packetevents.protocol.packettype.PacketType.Play
import com.github.retrooper.packetevents.protocol.player.Equipment
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot
import com.github.retrooper.packetevents.protocol.player.GameMode
import com.github.retrooper.packetevents.protocol.player.HumanoidArm
import com.github.retrooper.packetevents.protocol.player.InteractionHand
import com.github.retrooper.packetevents.protocol.player.TextureProperty
import com.github.retrooper.packetevents.protocol.player.UserProfile
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState
import com.github.retrooper.packetevents.protocol.world.waypoint.EmptyWaypointInfo
import com.github.retrooper.packetevents.protocol.world.waypoint.Vec3iWaypointInfo
import com.github.retrooper.packetevents.protocol.world.waypoint.WaypointIcon
import com.github.retrooper.packetevents.resources.ResourceLocation
import com.github.retrooper.packetevents.util.Either
import com.github.retrooper.packetevents.util.Vector3d
import com.github.retrooper.packetevents.util.Vector3i
import com.github.retrooper.packetevents.wrapper.PacketWrapper
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientAttack
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientChatCommand
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientChatCommandUnsigned
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockChange
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDisplayScoreboard
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRotation
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerResetScore
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerScoreboardObjective
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.NameTagVisibility
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAdvancements
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateScore
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWaypoint
import io.github.retrooper.packetevents.util.SpigotConversionUtil
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.inventory.ItemStack
import studio.sculk.SculkHandle
import studio.sculk.execution.EntityRef
import studio.sculk.execution.WorldKey
import studio.sculk.packet.Arm
import studio.sculk.packet.BlockChange
import studio.sculk.packet.BlockPosition
import studio.sculk.packet.ChatCommand
import studio.sculk.packet.ClientboundPacket
import studio.sculk.packet.DestroyEntities
import studio.sculk.packet.DisplayObjective
import studio.sculk.packet.EntityEquipment
import studio.sculk.packet.EntityMetadata
import studio.sculk.packet.EntityPose
import studio.sculk.packet.EntityPosition
import studio.sculk.packet.InteractEntity
import studio.sculk.packet.MultiBlockChange
import studio.sculk.packet.Packet
import studio.sculk.packet.PacketBlock
import studio.sculk.packet.PacketItem
import studio.sculk.packet.PacketType
import studio.sculk.packet.PlayerInfoAdd
import studio.sculk.packet.PlayerInfoRemove
import studio.sculk.packet.PlayerListName
import studio.sculk.packet.ResetScore
import studio.sculk.packet.RotateEntity
import studio.sculk.packet.RotateHead
import studio.sculk.packet.ScoreFormat
import studio.sculk.packet.ScoreboardObjective
import studio.sculk.packet.ScoreboardScore
import studio.sculk.packet.ScoreboardTeam
import studio.sculk.packet.SpawnEntity
import studio.sculk.packet.TeleportEntity
import studio.sculk.packet.Toast
import studio.sculk.packet.ToastFrame
import studio.sculk.packet.TrackedWaypoint
import studio.sculk.packet.paper.PaperViewers
import studio.sculk.packet.spi.EntityLayout
import studio.sculk.packet.spi.LazyBlocks
import studio.sculk.packet.spi.PacketBackend
import studio.sculk.packet.spi.PacketKeys
import studio.sculk.packet.spi.PacketSink
import studio.sculk.packet.spi.PacketVerdict
import studio.sculk.packet.spi.ViewerReach
import studio.sculk.packet.spi.WireEntry
import studio.sculk.packet.spi.WireKind
import studio.sculk.paper.PaperRuntime
import studio.sculk.version.MinecraftVersion
import java.util.EnumSet
import java.util.Optional
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Level
import com.github.retrooper.packetevents.protocol.color.Color as NativeColor
import com.github.retrooper.packetevents.protocol.entity.pose.EntityPose as NativePose
import com.github.retrooper.packetevents.protocol.score.ScoreFormat as NativeScoreFormat
import com.github.retrooper.packetevents.protocol.world.waypoint.TrackedWaypoint as NativeWaypoint

/** The backend over PacketEvents' wrappers. Loaded by name from [PacketEventsProvider] only. */
internal class PacketEventsBackend(private val runtime: PaperRuntime) : PacketBackend {
    private val api = PacketEvents.getAPI()
    private val paper = PaperViewers(runtime)
    private val version = runtime.platform.minecraft
    private val unreadable: MutableSet<PacketType<*>> = ConcurrentHashMap.newKeySet()

    override val name: String = "PacketEvents ${api.version}"

    override val types: Set<PacketType<*>> = PacketType.ALL.toSet()

    override val teleports: Boolean get() = true

    // The waypoint packet exists from 1.21.6; PacketEvents has no id for it on an older server.
    override fun sends(type: PacketType<*>): Boolean = type != PacketType.TRACKED_WAYPOINT || version.let { it == null || it >= WAYPOINTS }

    override fun start(sink: PacketSink): SculkHandle {
        val listener = object : PacketListener {
            override fun onPacketSend(event: PacketSendEvent) = handle(sink, event)

            override fun onPacketReceive(event: PacketReceiveEvent) = handle(sink, event)
        }
        val registered = api.eventManager.registerListener(listener, PacketListenerPriority.NORMAL)
        val bukkit = paper.listen(sink)
        return SculkHandle.once {
            api.eventManager.unregisterListener(registered)
            bukkit.close()
        }
    }

    override fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): Boolean {
        val player = paper.player(viewer) ?: return false
        val players = api.playerManager
        wrappers(packet).forEach { wrapper ->
            if (silently) players.sendPacketSilently(player, wrapper) else players.sendPacket(player, wrapper)
        }
        return true
    }

    override fun nextEntityId(world: WorldKey): Int = paper.nextEntityId(world)

    override fun world(viewer: UUID): WorldKey? = paper.world(viewer)

    override fun entity(viewer: UUID): EntityRef? = paper.entity(viewer)

    override fun connection(viewer: UUID): Any? = paper.connection(viewer)

    override fun owns(viewer: UUID): Boolean = paper.owns(viewer)

    override fun reach(viewer: UUID): ViewerReach? = paper.reach(viewer)

    override fun kick(viewer: UUID, reason: String) = paper.kick(viewer, reason)

    override fun resendBlocks(viewer: UUID, world: WorldKey, positions: Collection<BlockPosition>) =
        paper.resendBlocks(viewer, world, positions)

    override fun protocolVersion(viewer: UUID): Int? = paper.player(viewer)?.let { api.playerManager.getClientVersion(it).protocolVersion }

    // A packet PacketEvents cannot read or write on this server passes untouched, reported once per type: an
    // exception here would otherwise reach PacketEvents on the network thread for every such packet.
    private fun handle(sink: PacketSink, event: ProtocolPacketEvent) {
        if (event.connectionState != ConnectionState.PLAY) return
        val sculk = TYPES[event.packetType] ?: return
        try {
            handle(sink, event, sculk)
        } catch (failure: RuntimeException) {
            unreadable(sculk, failure)
        } catch (failure: LinkageError) {
            unreadable(sculk, failure)
        }
    }

    private fun unreadable(type: PacketType<*>, failure: Throwable) {
        if (unreadable.add(type)) {
            runtime.plugin.logger.log(
                Level.WARNING,
                "PacketEvents cannot read or rewrite $type packets on this server; they pass unseen.",
                failure,
            )
        }
    }

    // Most packets of a wanted type are claimed by nothing, so this path decides from the key alone and allocates nothing.
    private fun handle(sink: PacketSink, event: ProtocolPacketEvent, sculk: PacketType<*>) {
        val viewer = event.user.uuid ?: return
        if (!sink.wants(sculk)) return
        val key = peekKey(event)
        if (key != PacketKeys.NONE && !sink.interested(sculk, viewer, key)) return
        val (wrapper, packet) = decode(event) ?: return
        // Another listener's wrapper kept the key from being peeked: it is read from the decoded packet instead.
        val decodedKey = if (key == PacketKeys.NONE && event.packetType in KEYED) PacketKeys.of(packet) else null
        if (decodedKey != null && !sink.interested(sculk, viewer, decodedKey)) return
        when (val verdict = sink.received(viewer, packet)) {
            PacketVerdict.Keep -> {}

            PacketVerdict.Cancel -> event.isCancelled = true

            is PacketVerdict.Replace -> {
                write(wrapper, packet, verdict.packet)
                event.markForReEncode(true)
            }
        }
    }

    /**
     * The key leading a keyed packet: the entity id of metadata, the packed position of a block change or section
     * of a multi-block change. Read straight from the buffer, unless another listener's wrapper already read it,
     * which leaves the buffer's position its own; then from that wrapper, or [PacketKeys.NONE] when it is another.
     */
    private fun peekKey(event: ProtocolPacketEvent): Long {
        val read = event.lastUsedWrapper
        return when (event.packetType) {
            Play.Server.ENTITY_METADATA -> when (read) {
                null -> PacketKeys.entity(peekVarInt(event))
                is WrapperPlayServerEntityMetadata -> PacketKeys.entity(read.entityId)
                else -> PacketKeys.NONE
            }

            Play.Server.BLOCK_CHANGE -> when (read) {
                null -> PacketKeys.block(peekLong(event))
                is WrapperPlayServerBlockChange -> read.blockPosition.let { PacketKeys.chunk(it.x shr 4, it.z shr 4) }
                else -> PacketKeys.NONE
            }

            Play.Server.MULTI_BLOCK_CHANGE -> when (read) {
                null -> PacketKeys.section(peekLong(event))
                is WrapperPlayServerMultiBlockChange -> read.chunkPosition.let { PacketKeys.chunk(it.x, it.z) }
                else -> PacketKeys.NONE
            }

            else -> PacketKeys.NONE
        }
    }

    private fun peekVarInt(event: ProtocolPacketEvent): Int {
        val buffer = event.byteBuf
        val start = ByteBufHelper.readerIndex(buffer)
        return try {
            ByteBufHelper.readVarInt(buffer)
        } finally {
            ByteBufHelper.readerIndex(buffer, start)
        }
    }

    private fun peekLong(event: ProtocolPacketEvent): Long {
        val buffer = event.byteBuf
        val start = ByteBufHelper.readerIndex(buffer)
        return try {
            ByteBufHelper.readLong(buffer)
        } finally {
            ByteBufHelper.readerIndex(buffer, start)
        }
    }

    /** The packet as Sculk models it, decoded in full: a keyed packet reaches here only once its key is claimed. */
    private fun decode(event: ProtocolPacketEvent): Pair<PacketWrapper<*>, Packet>? = when (event.packetType) {
        Play.Server.BLOCK_CHANGE -> WrapperPlayServerBlockChange(event as PacketSendEvent).let { w ->
            w to BlockChange(position(w.blockPosition), block(w.blockState))
        }

        Play.Server.MULTI_BLOCK_CHANGE -> WrapperPlayServerMultiBlockChange(event as PacketSendEvent).let { w ->
            val client = event.user.clientVersion
            val encoded = w.blocks
            val positions = encoded.map { BlockPosition(it.x, it.y, it.z) }
            w to MultiBlockChange(LazyBlocks.of(positions) { i -> block(encoded[i].getBlockState(client)) })
        }

        Play.Server.SPAWN_ENTITY -> WrapperPlayServerSpawnEntity(event as PacketSendEvent).let { w ->
            val at = EntityPosition(w.position.x, w.position.y, w.position.z, w.yaw, w.pitch)
            w to SpawnEntity(w.entityId, w.uuid.orElse(UUID(0, 0)), w.entityType.name.key().asString(), at, w.headYaw, w.data)
        }

        Play.Server.ENTITY_METADATA -> WrapperPlayServerEntityMetadata(event as PacketSendEvent).let { w ->
            w to EntityMetadata(w.entityId, EntityLayout.decode(w.entityMetadata.mapNotNull(::wire)))
        }

        Play.Server.ENTITY_TELEPORT -> WrapperPlayServerEntityTeleport(event as PacketSendEvent).let { w ->
            w to TeleportEntity(w.entityId, EntityPosition(w.position.x, w.position.y, w.position.z, w.yaw, w.pitch), w.isOnGround)
        }

        Play.Server.DESTROY_ENTITIES -> WrapperPlayServerDestroyEntities(event as PacketSendEvent).let { w ->
            w to DestroyEntities(w.entityIds.toList())
        }

        Play.Client.CHAT_COMMAND_UNSIGNED -> WrapperPlayClientChatCommandUnsigned(event as PacketReceiveEvent).let { w ->
            w to ChatCommand(w.command, signed = false)
        }

        Play.Client.CHAT_COMMAND -> WrapperPlayClientChatCommand(event as PacketReceiveEvent).let { w ->
            w to
                ChatCommand(w.command, signed = true)
        }

        Play.Client.INTERACT_ENTITY -> WrapperPlayClientInteractEntity(event as PacketReceiveEvent).let { w ->
            val action = when (w.action) {
                WrapperPlayClientInteractEntity.InteractAction.ATTACK -> InteractEntity.Action.ATTACK
                WrapperPlayClientInteractEntity.InteractAction.INTERACT_AT -> InteractEntity.Action.INTERACT_AT
                else -> InteractEntity.Action.INTERACT
            }
            val hand = if (action == InteractEntity.Action.ATTACK) {
                null
            } else if (w.hand == InteractionHand.OFF_HAND) {
                InteractEntity.Hand.OFF_HAND
            } else {
                InteractEntity.Hand.MAIN_HAND
            }
            w to InteractEntity(w.entityId, action, hand, w.isSneaking.orElse(false))
        }

        // From 26.1 a left click has its own packet, with no sneaking flag.
        Play.Client.ATTACK -> WrapperPlayClientAttack(event as PacketReceiveEvent).let { w ->
            w to InteractEntity(w.entityId, InteractEntity.Action.ATTACK, null, sneaking = false)
        }

        else -> null
    }

    // Only rewritable types reach here: the engine refuses a replacement of any other.
    private fun write(wrapper: PacketWrapper<*>, original: Packet, packet: Packet) {
        when (packet) {
            is BlockChange -> (wrapper as WrapperPlayServerBlockChange).blockState = state(packet.block)

            is MultiBlockChange -> {
                val w = wrapper as WrapperPlayServerMultiBlockChange
                // Only the blocks a guard changed are converted back; the others keep their encoded state.
                val changed = LazyBlocks.changed(original as MultiBlockChange, packet)
                if (changed.isEmpty()) return
                w.blocks.forEach { encoded ->
                    changed[BlockPosition(encoded.x, encoded.y, encoded.z)]?.let { encoded.setBlockState(state(it)) }
                }
            }

            is EntityMetadata -> {
                val w = wrapper as WrapperPlayServerEntityMetadata
                val encoded = EntityLayout.encode(packet.values, version)
                val replaced = EntityLayout.replaced(encoded)
                w.entityMetadata = w.entityMetadata.filter { it.index !in replaced } + encoded.map(::native)
            }

            is ChatCommand -> (wrapper as WrapperPlayClientChatCommandUnsigned).command = packet.command

            else -> error("${packet.type} is not rewritable")
        }
    }

    private fun wrappers(packet: ClientboundPacket): List<PacketWrapper<*>> = when (packet) {
        is BlockChange -> listOf(WrapperPlayServerBlockChange(vector(packet.position), state(packet.block)))

        is MultiBlockChange -> packet.changes.entries.groupBy { (at, _) ->
            Triple(at.x shr 4, at.y shr 4, at.z shr 4)
        }.map { (section, changes) ->
            val blocks = changes.map { (at, block) -> WrapperPlayServerMultiBlockChange.EncodedBlock(state(block), at.x, at.y, at.z) }
            WrapperPlayServerMultiBlockChange(Vector3i(section.first, section.second, section.third), true, blocks.toTypedArray())
        }

        is SpawnEntity -> {
            val type =
                requireNotNull(EntityTypes.getByName(packet.entityType)) { "PacketEvents knows no entity type ${packet.entityType}." }
            val at = packet.position
            listOf(
                WrapperPlayServerSpawnEntity(
                    packet.entityId,
                    Optional.of(
                        packet.uuid,
                    ),
                    type, Vector3d(at.x, at.y, at.z), at.pitch, at.yaw, packet.headYaw, packet.data,
                    Optional.empty(),
                ),
            )
        }

        is EntityMetadata -> listOf(
            WrapperPlayServerEntityMetadata(packet.entityId, EntityLayout.encode(packet.values, version).map(::native)),
        )

        is TeleportEntity -> packet.position.let { at ->
            listOf(WrapperPlayServerEntityTeleport(packet.entityId, Vector3d(at.x, at.y, at.z), at.yaw, at.pitch, packet.onGround))
        }

        is DestroyEntities -> listOf(WrapperPlayServerDestroyEntities(*packet.entityIds.toIntArray()))

        is ScoreboardObjective -> listOf(
            WrapperPlayServerScoreboardObjective(
                packet.name,
                when (packet.action) {
                    ScoreboardObjective.Action.CREATE -> WrapperPlayServerScoreboardObjective.ObjectiveMode.CREATE
                    ScoreboardObjective.Action.REMOVE -> WrapperPlayServerScoreboardObjective.ObjectiveMode.REMOVE
                    ScoreboardObjective.Action.UPDATE -> WrapperPlayServerScoreboardObjective.ObjectiveMode.UPDATE
                },
                packet.title,
                WrapperPlayServerScoreboardObjective.RenderType.INTEGER,
                packet.format?.let(::native),
            ),
        )

        // Minecraft numbers the slots list, sidebar, below name, as ScoreboardSlot orders them.
        is DisplayObjective -> listOf(WrapperPlayServerDisplayScoreboard(packet.slot.ordinal, packet.objective.orEmpty()))

        is ScoreboardScore -> listOf(
            WrapperPlayServerUpdateScore(
                packet.owner,
                WrapperPlayServerUpdateScore.Action.CREATE_OR_UPDATE_ITEM,
                packet.objective,
                packet.value,
                packet.display,
                packet.format?.let(::native),
            ),
        )

        is ResetScore -> listOf(WrapperPlayServerResetScore(packet.owner, packet.objective))

        is ScoreboardTeam -> listOf(team(packet))

        is PlayerInfoAdd -> {
            val properties = listOfNotNull(packet.textures?.let { TextureProperty(TEXTURES, it.value, it.signature) })
            val info = WrapperPlayServerPlayerInfoUpdate.PlayerInfo(
                UserProfile(packet.uuid, packet.name, properties),
                packet.listed,
                packet.latency,
                GameMode.SURVIVAL,
                packet.displayName,
                null,
                packet.listOrder,
            )
            val actions = EnumSet.of(
                WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER,
                WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LISTED,
            )
            // Only a listed entry shows its name and latency; the list order exists on 1.21.2 and later only.
            if (packet.listed) {
                actions += WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_DISPLAY_NAME
                actions += WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LATENCY
            }
            if (packet.listOrder != 0) actions += WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LIST_ORDER
            listOf(WrapperPlayServerPlayerInfoUpdate(actions, listOf(info)))
        }

        is PlayerInfoRemove -> listOf(WrapperPlayServerPlayerInfoRemove(packet.uuids))

        is EntityEquipment -> listOf(
            WrapperPlayServerEntityEquipment(
                packet.entityId,
                packet.items.map { (slot, item) -> Equipment(slot(slot), SpigotConversionUtil.fromBukkitItemStack(bukkit(item))) },
            ),
        )

        is RotateHead -> listOf(WrapperPlayServerEntityHeadLook(packet.entityId, packet.headYaw))

        is RotateEntity -> listOf(WrapperPlayServerEntityRotation(packet.entityId, packet.yaw, packet.pitch, packet.onGround))

        is TrackedWaypoint -> listOf(waypoint(packet))

        is Toast -> toast(packet)

        is PlayerListName -> listOf(
            WrapperPlayServerPlayerInfoUpdate(
                EnumSet.of(WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_DISPLAY_NAME),
                listOf(WrapperPlayServerPlayerInfoUpdate.PlayerInfo(packet.uuid).apply { displayName = packet.name }),
            ),
        )
    }

    // ADR-0056: a hidden advancement, already completed, shows its toast; removed in the same flush, it
    // never reaches the server's advancement data or the advancements screen.
    private fun toast(packet: Toast): List<PacketWrapper<*>> {
        val key = ResourceLocation("sculk", "toast/${UUID.randomUUID()}")
        val frame = when (packet.frame) {
            ToastFrame.TASK -> AdvancementType.TASK
            ToastFrame.GOAL -> AdvancementType.GOAL
            ToastFrame.CHALLENGE -> AdvancementType.CHALLENGE
        }
        val icon = SpigotConversionUtil.fromBukkitItemStack(bukkit(packet.icon))
        val display = AdvancementDisplay(packet.title, Component.empty(), icon, frame, null, true, true)
        val advancement = Advancement(null, display, listOf(TOAST_CRITERION), listOf(listOf(TOAST_CRITERION)), false)
        val done = AdvancementProgress(mapOf(TOAST_CRITERION to AdvancementProgress.CriterionProgress(System.currentTimeMillis())))
        return listOf(
            WrapperPlayServerUpdateAdvancements(false, listOf(AdvancementHolder(key, advancement)), emptySet(), mapOf(key to done), false),
            WrapperPlayServerUpdateAdvancements(false, emptyList(), setOf(key), emptyMap(), false),
        )
    }

    private fun waypoint(packet: TrackedWaypoint): WrapperPlayServerWaypoint {
        val operation = when (packet.action) {
            TrackedWaypoint.Action.TRACK -> WrapperPlayServerWaypoint.Operation.TRACK
            TrackedWaypoint.Action.UNTRACK -> WrapperPlayServerWaypoint.Operation.UNTRACK
            TrackedWaypoint.Action.UPDATE -> WrapperPlayServerWaypoint.Operation.UPDATE
        }
        val icon = WaypointIcon(ResourceLocation(packet.style), packet.color?.let(::NativeColor))
        val info = packet.position?.let { Vec3iWaypointInfo(vector(it)) } ?: EmptyWaypointInfo.EMPTY
        return WrapperPlayServerWaypoint(operation, NativeWaypoint(Either.createLeft(packet.id), icon, info))
    }

    private fun slot(slot: EntityEquipment.Slot): EquipmentSlot = when (slot) {
        EntityEquipment.Slot.MAIN_HAND -> EquipmentSlot.MAIN_HAND
        EntityEquipment.Slot.OFF_HAND -> EquipmentSlot.OFF_HAND
        EntityEquipment.Slot.FEET -> EquipmentSlot.BOOTS
        EntityEquipment.Slot.LEGS -> EquipmentSlot.LEGGINGS
        EntityEquipment.Slot.CHEST -> EquipmentSlot.CHEST_PLATE
        EntityEquipment.Slot.HEAD -> EquipmentSlot.HELMET
    }

    private fun bukkit(item: PacketItem): ItemStack = item.handle as? ItemStack
        ?: throw IllegalArgumentException("A packet item on Paper is a Bukkit ItemStack, not ${item.handle::class.java.name}.")

    private fun team(packet: ScoreboardTeam): WrapperPlayServerTeams {
        val mode = when (packet.action) {
            ScoreboardTeam.Action.CREATE -> WrapperPlayServerTeams.TeamMode.CREATE
            ScoreboardTeam.Action.REMOVE -> WrapperPlayServerTeams.TeamMode.REMOVE
            ScoreboardTeam.Action.UPDATE -> WrapperPlayServerTeams.TeamMode.UPDATE
            ScoreboardTeam.Action.ADD_ENTRIES -> WrapperPlayServerTeams.TeamMode.ADD_ENTITIES
            ScoreboardTeam.Action.REMOVE_ENTRIES -> WrapperPlayServerTeams.TeamMode.REMOVE_ENTITIES
        }
        val carriesLook = packet.action == ScoreboardTeam.Action.CREATE || packet.action == ScoreboardTeam.Action.UPDATE
        // PacketEvents writes a null colour as RESET, the colour of a team that sets none.
        val look = if (carriesLook) {
            WrapperPlayServerTeams.ScoreBoardTeamInfo(
                Component.empty(),
                packet.prefix,
                packet.suffix,
                if (packet.nameTagVisible) NameTagVisibility.ALWAYS else NameTagVisibility.NEVER,
                if (packet.collides) WrapperPlayServerTeams.CollisionRule.ALWAYS else WrapperPlayServerTeams.CollisionRule.NEVER,
                null,
                WrapperPlayServerTeams.OptionData.NONE,
            )
        } else {
            null
        }
        return WrapperPlayServerTeams(packet.name, mode, look, packet.entries)
    }

    private fun native(format: ScoreFormat): NativeScoreFormat = when (format) {
        ScoreFormat.Blank -> NativeScoreFormat.blankScore()
        is ScoreFormat.Styled -> NativeScoreFormat.styledScore(format.style)
        is ScoreFormat.Fixed -> NativeScoreFormat.fixedScore(format.text)
    }

    private fun native(entry: WireEntry): EntityData<*> = when (entry.kind) {
        WireKind.BYTE -> EntityData(entry.index, EntityDataTypes.BYTE, entry.value as Byte)

        WireKind.BOOLEAN -> EntityData(entry.index, EntityDataTypes.BOOLEAN, entry.value as Boolean)

        WireKind.OPTIONAL_COMPONENT -> EntityData(
            entry.index,
            EntityDataTypes.OPTIONAL_ADV_COMPONENT,
            Optional.ofNullable(entry.value as Component?),
        )

        WireKind.COMPONENT -> EntityData(entry.index, EntityDataTypes.ADV_COMPONENT, entry.value as Component)

        WireKind.POSE -> EntityData(entry.index, EntityDataTypes.ENTITY_POSE, NativePose.valueOf((entry.value as EntityPose).name))

        WireKind.ARM -> EntityData(entry.index, EntityDataTypes.HUMANOID_ARM, HumanoidArm.valueOf((entry.value as Arm).name))
    }

    private fun wire(data: EntityData<*>): WireEntry? {
        if (data.index !in EntityLayout.DECODED) return null
        return when (val value = data.value) {
            is Byte -> WireEntry(data.index, WireKind.BYTE, value)
            is Boolean -> WireEntry(data.index, WireKind.BOOLEAN, value)
            is Optional<*> -> WireEntry(data.index, WireKind.OPTIONAL_COMPONENT, value.orElse(null)?.let(::component))
            else -> null
        }
    }

    private fun component(value: Any): Component? = when (value) {
        is Component -> value
        is String -> GsonComponentSerializer.gson().deserialize(value)
        else -> null
    }

    private fun position(at: Vector3i) = BlockPosition(at.x, at.y, at.z)

    private fun vector(at: BlockPosition) = Vector3i(at.x, at.y, at.z)

    private fun block(state: WrappedBlockState): PacketBlock = PacketBlock(SpigotConversionUtil.toBukkitBlockData(state).asString)

    private fun state(block: PacketBlock): WrappedBlockState = SpigotConversionUtil.fromBukkitBlockData(Bukkit.createBlockData(block.state))

    private companion object {
        const val TEXTURES = "textures"
        const val TOAST_CRITERION = "shown"

        val WAYPOINTS: MinecraftVersion = MinecraftVersion.of(1, 21, 6)

        val TYPES: Map<Any, PacketType<*>> = mapOf(
            Play.Server.BLOCK_CHANGE to PacketType.BLOCK_CHANGE,
            Play.Server.MULTI_BLOCK_CHANGE to PacketType.MULTI_BLOCK_CHANGE,
            Play.Server.SPAWN_ENTITY to PacketType.SPAWN_ENTITY,
            Play.Server.ENTITY_METADATA to PacketType.ENTITY_METADATA,
            Play.Server.ENTITY_TELEPORT to PacketType.TELEPORT_ENTITY,
            Play.Server.DESTROY_ENTITIES to PacketType.DESTROY_ENTITIES,
            Play.Client.CHAT_COMMAND_UNSIGNED to PacketType.CHAT_COMMAND,
            Play.Client.CHAT_COMMAND to PacketType.CHAT_COMMAND,
            Play.Client.INTERACT_ENTITY to PacketType.INTERACT_ENTITY,
            Play.Client.ATTACK to PacketType.INTERACT_ENTITY,
        )

        // The types whose key is checked before they are decoded, as the engine's guards claim them by key.
        val KEYED: Set<Any> = setOf(Play.Server.BLOCK_CHANGE, Play.Server.MULTI_BLOCK_CHANGE, Play.Server.ENTITY_METADATA)
    }
}
