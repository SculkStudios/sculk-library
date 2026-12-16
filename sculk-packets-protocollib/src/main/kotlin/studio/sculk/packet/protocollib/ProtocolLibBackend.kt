package studio.sculk.packet.protocollib

import com.comphenix.protocol.PacketType.Play
import com.comphenix.protocol.ProtocolLibrary
import com.comphenix.protocol.events.ListenerPriority
import com.comphenix.protocol.events.PacketAdapter
import com.comphenix.protocol.events.PacketContainer
import com.comphenix.protocol.events.PacketEvent
import com.comphenix.protocol.reflect.EquivalentConverter
import com.comphenix.protocol.wrappers.BukkitConverters
import com.comphenix.protocol.wrappers.EnumWrappers
import com.comphenix.protocol.wrappers.Pair
import com.comphenix.protocol.wrappers.PlayerInfoData
import com.comphenix.protocol.wrappers.WrappedBlockData
import com.comphenix.protocol.wrappers.WrappedChatComponent
import com.comphenix.protocol.wrappers.WrappedComponentStyle
import com.comphenix.protocol.wrappers.WrappedDataValue
import com.comphenix.protocol.wrappers.WrappedDataWatcher
import com.comphenix.protocol.wrappers.WrappedGameProfile
import com.comphenix.protocol.wrappers.WrappedNumberFormat
import com.comphenix.protocol.wrappers.WrappedSignedProperty
import com.comphenix.protocol.wrappers.WrappedTeamParameters
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.Registry
import org.bukkit.block.data.BlockData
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
import studio.sculk.packet.ScoreboardSlot
import studio.sculk.packet.ScoreboardTeam
import studio.sculk.packet.SpawnEntity
import studio.sculk.packet.TeleportEntity
import studio.sculk.packet.Toast
import studio.sculk.packet.TrackedWaypoint
import studio.sculk.packet.paper.PaperViewers
import studio.sculk.packet.spi.EntityLayout
import studio.sculk.packet.spi.LazyBlocks
import studio.sculk.packet.spi.PacketBackend
import studio.sculk.packet.spi.PacketKeys
import studio.sculk.packet.spi.PacketSink
import studio.sculk.packet.spi.PacketVerdict
import studio.sculk.packet.spi.ViewerReach
import studio.sculk.packet.spi.WaypointWire
import studio.sculk.packet.spi.WireEntry
import studio.sculk.packet.spi.WireKind
import studio.sculk.paper.PaperRuntime
import studio.sculk.version.MinecraftVersion
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Type
import java.util.EnumSet
import java.util.Optional
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Level
import com.comphenix.protocol.PacketType as NativeType
import com.comphenix.protocol.wrappers.BlockPosition as NativePosition

/**
 * The best-effort backend over ProtocolLib's structure modifiers, which read packet fields by type
 * and index and so follow Minecraft's field order. It does not decode teleports: their
 * `PositionMoveRotation` has no wrapper in 5.4.0, so virtual entities move by spawning again.
 * Loaded by name from [ProtocolLibProvider] only.
 */
internal class ProtocolLibBackend(private val runtime: PaperRuntime) : PacketBackend {
    private val manager = ProtocolLibrary.getProtocolManager()
    private val paper = PaperViewers(runtime)
    private val version = runtime.platform.minecraft
    private val gson = GsonComponentSerializer.gson()
    private val unreadable: MutableSet<PacketType<*>> = ConcurrentHashMap.newKeySet()
    private val useActionLayout = ConcurrentHashMap<Class<*>, Boolean>()

    override val name: String = "ProtocolLib ${ProtocolLibrary.getPlugin().pluginMeta.version}"

    override val types: Set<PacketType<*>> = TYPES.values.toSet()

    override val teleports: Boolean get() = false

    // ProtocolLib knows the waypoint packet only in its 26.x development builds, and Minecraft from 1.21.6.
    override fun sends(type: PacketType<*>): Boolean = when (type) {
        PacketType.TRACKED_WAYPOINT -> WAYPOINT_TYPE != null && version.let { it == null || it >= WAYPOINTS }

        // Neither has a ProtocolLib wrapper on every anchor, and fields written by position would be guesses.
        PacketType.TOAST, PacketType.PLAYER_LIST_NAME -> false

        else -> true
    }

    override fun start(sink: PacketSink): SculkHandle {
        val adapter = object : PacketAdapter(runtime.plugin, ListenerPriority.NORMAL, TYPES.keys) {
            override fun onPacketSending(event: PacketEvent) = handle(sink, event)

            override fun onPacketReceiving(event: PacketEvent) = handle(sink, event)
        }
        manager.addPacketListener(adapter)
        val bukkit = paper.listen(sink)
        return SculkHandle.once {
            manager.removePacketListener(adapter)
            bukkit.close()
        }
    }

    override fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): Boolean {
        val player = paper.player(viewer) ?: return false
        containers(packet).forEach { manager.sendServerPacket(player, it, !silently) }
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

    override fun protocolVersion(viewer: UUID): Int? = paper.player(viewer)?.let(manager::getProtocolVersion)

    private fun handle(sink: PacketSink, event: PacketEvent) {
        if (event.isPlayerTemporary) return
        val sculk = TYPES[event.packetType] ?: return
        if (!sink.wants(sculk)) return
        val viewer = event.player?.uniqueId ?: return
        // A field layout ProtocolLib cannot read on this server leaves the packet untouched, reported once per type.
        val packet = try {
            decode(event.packet, sink, sculk, viewer)
        } catch (failure: RuntimeException) {
            if (unreadable.add(
                    sculk,
                )
            ) {
                runtime.plugin.logger.log(
                    Level.WARNING,
                    "ProtocolLib cannot read $sculk packets on this server; they pass unseen.",
                    failure,
                )
            }
            null
        } ?: return
        when (val verdict = sink.received(viewer, packet)) {
            PacketVerdict.Keep -> {}

            PacketVerdict.Cancel -> event.isCancelled = true

            // The same packet object may be on its way to other players; a copy keeps the change to this one.
            is PacketVerdict.Replace -> event.packet = event.packet.shallowClone().also { write(it, packet, verdict.packet) }
        }
    }

    /**
     * The packet as Sculk models it, or null when [sink] claims no [type] packet of its key for [viewer]: then the
     * costly part is never read. Asked directly, as a closure over the three would be allocated for every packet.
     */
    private fun decode(container: PacketContainer, sink: PacketSink, type: PacketType<*>, viewer: UUID): Packet? = when (container.type) {
        Play.Server.BLOCK_CHANGE -> {
            val at = container.blockPositionModifier.read(0)
            if (sink.interested(type, viewer, PacketKeys.chunk(at.x shr 4, at.z shr 4))) {
                BlockChange(position(at), block(container.blockData.read(0)))
            } else {
                null
            }
        }

        Play.Server.MULTI_BLOCK_CHANGE -> {
            val section = container.sectionPositions.read(0)
            if (sink.interested(type, viewer, PacketKeys.chunk(section.x, section.z))) {
                val offsets = container.shortArrays.read(0)
                val blocks = container.blockDataArrays.read(0)
                MultiBlockChange(LazyBlocks.of(offsets.map { unpack(section, it) }) { index -> block(blocks[index]) })
            } else {
                null
            }
        }

        Play.Server.SPAWN_ENTITY -> {
            val doubles = container.doubles
            val bytes = container.bytes
            val at = EntityPosition(doubles.read(0), doubles.read(1), doubles.read(2), angle(bytes.read(1)), angle(bytes.read(0)))
            val ints = container.integers
            SpawnEntity(
                ints.read(0),
                container.uuiDs.read(0),
                container.entityTypeModifier.read(0).key.asString(),
                at,
                angle(bytes.read(2)),
                ints.read(ints.size() - 1),
            )
        }

        Play.Server.ENTITY_METADATA -> {
            val entityId = container.integers.read(0)
            if (sink.interested(type, viewer, PacketKeys.entity(entityId))) {
                EntityMetadata(entityId, EntityLayout.decode(container.dataValueCollectionModifier.read(0).mapNotNull(::wire)))
            } else {
                null
            }
        }

        Play.Server.ENTITY_DESTROY -> DestroyEntities(container.intLists.read(0))

        Play.Client.CHAT_COMMAND -> ChatCommand(container.strings.read(0), signed = false)

        Play.Client.CHAT_COMMAND_SIGNED -> ChatCommand(container.strings.read(0), signed = true)

        Play.Client.USE_ENTITY -> if (hasUseAction(container.handle.javaClass)) interactWithAction(container) else interactAt(container)

        else -> null
    }

    private fun interactWithAction(container: PacketContainer): InteractEntity {
        val use = container.enumEntityUseActions.read(0)
        val action = when (use.action) {
            EnumWrappers.EntityUseAction.ATTACK -> InteractEntity.Action.ATTACK
            EnumWrappers.EntityUseAction.INTERACT_AT -> InteractEntity.Action.INTERACT_AT
            else -> InteractEntity.Action.INTERACT
        }
        val hand = when {
            action == InteractEntity.Action.ATTACK -> null
            use.hand == EnumWrappers.Hand.OFF_HAND -> InteractEntity.Hand.OFF_HAND
            else -> InteractEntity.Hand.MAIN_HAND
        }
        return InteractEntity(container.integers.read(0), action, hand, container.booleans.readSafely(0) ?: false)
    }

    // From 26.1 the packet carries no action: it is always a use at a point, and attacks have their own packet.
    private fun interactAt(container: PacketContainer): InteractEntity {
        val hand = if (container.hands.readSafely(0) == EnumWrappers.Hand.OFF_HAND) {
            InteractEntity.Hand.OFF_HAND
        } else {
            InteractEntity.Hand.MAIN_HAND
        }
        return InteractEntity(
            container.integers.read(0),
            InteractEntity.Action.INTERACT_AT,
            hand,
            container.booleans.readSafely(0) ?: false,
        )
    }

    private fun hasUseAction(type: Class<*>): Boolean = useActionLayout.computeIfAbsent(type) { packet ->
        packet.declaredFields.any { it.type.simpleName == "Action" && it.type.enclosingClass == packet }
    }

    // Only rewritable types reach here: the engine refuses a replacement of any other.
    private fun write(container: PacketContainer, original: Packet, packet: Packet) {
        when (packet) {
            is BlockChange -> container.blockData.write(0, native(packet.block))

            is MultiBlockChange -> {
                // Only the blocks a guard changed are converted back; the others keep the server's own data.
                val changed = LazyBlocks.changed(original as MultiBlockChange, packet)
                if (changed.isEmpty()) return
                val section = container.sectionPositions.read(0)
                val offsets = container.shortArrays.read(0)
                val blocks = container.blockDataArrays.read(0).copyOf()
                offsets.indices.forEach { index -> changed[unpack(section, offsets[index])]?.let { blocks[index] = native(it) } }
                container.blockDataArrays.write(0, blocks)
            }

            is EntityMetadata -> {
                val encoded = EntityLayout.encode(packet.values, version)
                val replaced = EntityLayout.replaced(encoded)
                val kept = container.dataValueCollectionModifier.read(0).filter { it.index !in replaced }
                container.dataValueCollectionModifier.write(0, kept + encoded.map(::native))
            }

            is ChatCommand -> container.strings.write(0, packet.command)

            else -> error("${packet.type} is not rewritable")
        }
    }

    private fun containers(packet: ClientboundPacket): List<PacketContainer> = when (packet) {
        is BlockChange -> listOf(
            manager.createPacket(Play.Server.BLOCK_CHANGE).apply {
                blockPositionModifier.write(0, NativePosition(packet.position.x, packet.position.y, packet.position.z))
                blockData.write(0, native(packet.block))
            },
        )

        is MultiBlockChange -> packet.changes.entries.groupBy { (at, _) ->
            Triple(at.x shr 4, at.y shr 4, at.z shr 4)
        }.map { (section, changes) ->
            manager.createPacket(Play.Server.MULTI_BLOCK_CHANGE).apply {
                sectionPositions.write(0, NativePosition(section.first, section.second, section.third))
                shortArrays.write(0, ShortArray(changes.size) { pack(changes[it].key) })
                blockDataArrays.write(0, Array(changes.size) { native(changes[it].value) })
            }
        }

        is SpawnEntity -> listOf(
            manager.createPacket(Play.Server.SPAWN_ENTITY).apply {
                val type = requireNotNull(NamespacedKey.fromString(packet.entityType)?.let(Registry.ENTITY_TYPE::get)) {
                    "This server knows no entity type ${packet.entityType}."
                }
                integers.write(0, packet.entityId)
                if (packet.data != 0) integers.write(integers.size() - 1, packet.data)
                uuiDs.write(0, packet.uuid)
                entityTypeModifier.write(0, type)
                doubles.write(0, packet.position.x).write(1, packet.position.y).write(2, packet.position.z)
                bytes.write(0, angle(packet.position.pitch)).write(1, angle(packet.position.yaw)).write(2, angle(packet.headYaw))
            },
        )

        is EntityMetadata -> listOf(
            manager.createPacket(Play.Server.ENTITY_METADATA).apply {
                integers.write(0, packet.entityId)
                dataValueCollectionModifier.write(0, EntityLayout.encode(packet.values, version).map(::native))
            },
        )

        is DestroyEntities -> listOf(manager.createPacket(Play.Server.ENTITY_DESTROY).apply { intLists.write(0, packet.entityIds) })

        is TeleportEntity -> throw UnsupportedOperationException(
            "The ProtocolLib backend does not send teleports; virtual entities spawn again instead.",
        )

        // Every field is written, the unused ones too: a packet ProtocolLib makes may hold nulls the encoder rejects.
        is ScoreboardObjective -> listOf(
            manager.createPacket(Play.Server.SCOREBOARD_OBJECTIVE).apply {
                strings.write(0, packet.name)
                integers.write(0, packet.action.ordinal)
                chatComponents.write(0, wrapped(packet.title))
                renderTypes.write(0, EnumWrappers.RenderType.INTEGER)
                getOptionals(NUMBER_FORMAT).write(0, Optional.ofNullable(packet.format?.let(::native)))
            },
        )

        is DisplayObjective -> listOf(
            manager.createPacket(Play.Server.SCOREBOARD_DISPLAY_OBJECTIVE).apply {
                displaySlots.write(0, slot(packet.slot))
                strings.write(0, packet.objective.orEmpty())
            },
        )

        // The two optionals are the display, then the number format, in Minecraft's field order.
        is ScoreboardScore -> listOf(
            manager.createPacket(Play.Server.SCOREBOARD_SCORE).apply {
                strings.write(0, packet.owner).write(1, packet.objective)
                integers.write(0, packet.value)
                getOptionals(CHAT).write(0, Optional.ofNullable(packet.display?.let(::wrapped)))
                getOptionals(NUMBER_FORMAT).write(1, Optional.ofNullable(packet.format?.let(::native)))
            },
        )

        is ResetScore -> listOf(
            manager.createPacket(Play.Server.RESET_SCORE).apply { strings.write(0, packet.owner).write(1, packet.objective) },
        )

        is ScoreboardTeam -> listOf(team(packet))

        is PlayerInfoAdd -> listOf(
            manager.createPacket(Play.Server.PLAYER_INFO).apply {
                val profile = WrappedGameProfile(packet.uuid, packet.name)
                packet.textures?.let { profile.properties.put(TEXTURES, WrappedSignedProperty(TEXTURES, it.value, it.signature)) }
                val info = PlayerInfoData(
                    packet.uuid,
                    packet.latency,
                    packet.listed,
                    EnumWrappers.NativeGameMode.SURVIVAL,
                    profile,
                    packet.displayName?.let(::wrapped),
                    packet.listOrder,
                    null,
                )
                val actions = EnumSet.of(EnumWrappers.PlayerInfoAction.ADD_PLAYER, EnumWrappers.PlayerInfoAction.UPDATE_LISTED)
                // Only a listed entry shows its name and latency; the list order exists on 1.21.2 and later only.
                if (packet.listed) {
                    actions += EnumWrappers.PlayerInfoAction.UPDATE_DISPLAY_NAME
                    actions += EnumWrappers.PlayerInfoAction.UPDATE_LATENCY
                }
                if (packet.listOrder != 0) actions += EnumWrappers.PlayerInfoAction.UPDATE_LIST_ORDER
                playerInfoActions.write(0, actions)
                // ProtocolLib counts the action set among the collections on some versions; the entries are always the last.
                val lists = playerInfoDataLists
                lists.write(lists.size() - 1, listOf(info))
            },
        )

        is PlayerInfoRemove -> listOf(manager.createPacket(Play.Server.PLAYER_INFO_REMOVE).apply { uuidLists.write(0, packet.uuids) })

        is EntityEquipment -> listOf(
            manager.createPacket(Play.Server.ENTITY_EQUIPMENT).apply {
                integers.write(0, packet.entityId)
                slotStackPairLists.write(0, packet.items.map { (slot, item) -> Pair(slot(slot), bukkit(item)) })
            },
        )

        is RotateHead -> listOf(
            manager.createPacket(Play.Server.ENTITY_HEAD_ROTATION).apply {
                integers.write(0, packet.entityId)
                bytes.write(0, angle(packet.headYaw))
            },
        )

        // Minecraft's rotation packet writes its id, both angles and the ground flag; the unused position fields stay zero.
        is RotateEntity -> listOf(
            manager.createPacket(Play.Server.ENTITY_LOOK).apply {
                integers.write(0, packet.entityId)
                bytes.write(0, angle(packet.yaw)).write(1, angle(packet.pitch))
                booleans.write(0, packet.onGround)
            },
        )

        is TrackedWaypoint -> listOf(waypoint(packet))

        is Toast, is PlayerListName -> error("ProtocolLib cannot send ${packet.type}; Packets.canSend refuses it.")
    }

    // No ProtocolLib build wraps TrackedWaypoint, an abstract class chosen by kind; the packet is read
    // from its wire form by the server's own codec instead, so no field is guessed by position.
    private fun waypoint(packet: TrackedWaypoint): PacketContainer {
        val type = checkNotNull(WAYPOINT_TYPE) { "This ProtocolLib has no waypoint packet." }
        val buffer = CREATE_BUFFER.invoke(null)
        buffer.javaClass.getMethod("writeBytes", ByteArray::class.java).invoke(buffer, WaypointWire.encode(packet))
        return PacketContainer.fromPacket(PacketContainer.deserializeFromBuffer(type, buffer))
    }

    private fun slot(slot: EntityEquipment.Slot): EnumWrappers.ItemSlot = when (slot) {
        EntityEquipment.Slot.MAIN_HAND -> EnumWrappers.ItemSlot.MAINHAND
        EntityEquipment.Slot.OFF_HAND -> EnumWrappers.ItemSlot.OFFHAND
        EntityEquipment.Slot.FEET -> EnumWrappers.ItemSlot.FEET
        EntityEquipment.Slot.LEGS -> EnumWrappers.ItemSlot.LEGS
        EntityEquipment.Slot.CHEST -> EnumWrappers.ItemSlot.CHEST
        EntityEquipment.Slot.HEAD -> EnumWrappers.ItemSlot.HEAD
    }

    private fun bukkit(item: PacketItem): ItemStack = item.handle as? ItemStack
        ?: throw IllegalArgumentException("A packet item on Paper is a Bukkit ItemStack, not ${item.handle::class.java.name}.")

    // Minecraft numbers the methods create, remove, update, add entries, remove entries, as ScoreboardTeam.Action orders them.
    private fun team(packet: ScoreboardTeam): PacketContainer = manager.createPacket(Play.Server.SCOREBOARD_TEAM).apply {
        integers.write(0, packet.action.ordinal)
        strings.write(0, packet.name)
        getSpecificModifier(Collection::class.java).write(0, packet.entries)
        val carriesLook = packet.action == ScoreboardTeam.Action.CREATE || packet.action == ScoreboardTeam.Action.UPDATE
        val look = if (carriesLook) {
            WrappedTeamParameters.newBuilder()
                .displayName(wrapped(Component.empty()))
                .prefix(wrapped(packet.prefix))
                .suffix(wrapped(packet.suffix))
                .nametagVisibility(if (packet.nameTagVisible) EnumWrappers.TeamVisibility.ALWAYS else EnumWrappers.TeamVisibility.NEVER)
                .collisionRule(if (packet.collides) EnumWrappers.TeamCollisionRule.ALWAYS else EnumWrappers.TeamCollisionRule.NEVER)
                .color(EnumWrappers.ChatFormatting.RESET)
                .options(0)
                .build()
        } else {
            null
        }
        optionalTeamParameters.write(0, Optional.ofNullable(look))
    }

    private fun slot(slot: ScoreboardSlot): EnumWrappers.DisplaySlot = when (slot) {
        ScoreboardSlot.LIST -> EnumWrappers.DisplaySlot.LIST
        ScoreboardSlot.SIDEBAR -> EnumWrappers.DisplaySlot.SIDEBAR
        ScoreboardSlot.BELOW_NAME -> EnumWrappers.DisplaySlot.BELOW_NAME
    }

    private fun native(format: ScoreFormat): WrappedNumberFormat = when (format) {
        ScoreFormat.Blank -> WrappedNumberFormat.blank()

        // A style's JSON is the component JSON of empty text in that style, without the text.
        is ScoreFormat.Styled -> WrappedNumberFormat.styled(
            WrappedComponentStyle.fromJson(gson.serializeToTree(Component.text("", format.style)).asJsonObject.apply { remove("text") }),
        )

        is ScoreFormat.Fixed -> WrappedNumberFormat.fixed(wrapped(format.text))
    }

    private fun wrapped(component: Component): WrappedChatComponent = WrappedChatComponent.fromJson(gson.serialize(component))

    private fun native(entry: WireEntry): WrappedDataValue = when (entry.kind) {
        WireKind.BYTE -> WrappedDataValue(entry.index, WrappedDataWatcher.Registry.get(Byte::class.javaObjectType as Type), entry.value)

        WireKind.BOOLEAN -> WrappedDataValue(
            entry.index,
            WrappedDataWatcher.Registry.get(Boolean::class.javaObjectType as Type),
            entry.value,
        )

        WireKind.OPTIONAL_COMPONENT -> WrappedDataValue(
            entry.index,
            WrappedDataWatcher.Registry.getChatComponentSerializer(true),
            Optional.ofNullable((entry.value as Component?)?.let(::handle)),
        )

        WireKind.COMPONENT -> WrappedDataValue(
            entry.index,
            WrappedDataWatcher.Registry.getChatComponentSerializer(false),
            handle(entry.value as Component),
        )

        WireKind.POSE -> WrappedDataValue(
            entry.index,
            WrappedDataWatcher.Registry.get(EnumWrappers.getEntityPoseClass() as Type),
            EnumWrappers.EntityPose.valueOf((entry.value as EntityPose).name).toNms(),
        )

        // HumanoidArm has no ProtocolLib wrapper; the server's own enum constant is looked up by name.
        WireKind.ARM -> WrappedDataValue(
            entry.index,
            WrappedDataWatcher.Registry.get(humanoidArm as Type),
            armConstant((entry.value as Arm).name),
        )
    }

    private fun armConstant(name: String): Any = humanoidArm.enumConstants.first { (it as Enum<*>).name == name }

    private fun wire(value: WrappedDataValue): WireEntry? {
        if (value.index !in EntityLayout.DECODED) return null
        return when (val raw = value.rawValue) {
            is Byte -> WireEntry(value.index, WireKind.BYTE, raw)
            is Boolean -> WireEntry(value.index, WireKind.BOOLEAN, raw)
            is Optional<*> -> WireEntry(value.index, WireKind.OPTIONAL_COMPONENT, raw.orElse(null)?.let(::component))
            else -> null
        }
    }

    private fun handle(component: Component): Any = WrappedChatComponent.fromJson(gson.serialize(component)).handle

    private fun component(handle: Any): Component = gson.deserialize(WrappedChatComponent.fromHandle(handle).json)

    private fun position(at: NativePosition) = BlockPosition(at.x, at.y, at.z)

    // Minecraft packs a section-relative position as x << 8 | z << 4 | y.
    private fun pack(at: BlockPosition): Short = (((at.x and 15) shl 8) or ((at.z and 15) shl 4) or (at.y and 15)).toShort()

    private fun unpack(section: NativePosition, packed: Short): BlockPosition {
        val bits = packed.toInt()
        return BlockPosition(
            (section.x shl 4) + (bits ushr 8 and 15),
            (section.y shl 4) + (bits and 15),
            (section.z shl 4) + (bits ushr 4 and 15),
        )
    }

    private fun angle(degrees: Float): Byte = (degrees * 256f / 360f).toInt().toByte()

    private fun angle(packed: Byte): Float = packed * 360f / 256f

    private fun block(data: WrappedBlockData): PacketBlock = PacketBlock((FROM_STATE.invoke(null, data.handle) as BlockData).asString)

    private fun native(block: PacketBlock): WrappedBlockData =
        WrappedBlockData.fromHandle(TO_STATE.invoke(Bukkit.createBlockData(block.state)))

    private companion object {
        const val TEXTURES = "textures"

        val humanoidArm: Class<*> by lazy {
            Class.forName("net.minecraft.world.entity.HumanoidArm", true, Bukkit.getServer().javaClass.classLoader)
        }

        val WAYPOINTS: MinecraftVersion = MinecraftVersion.of(1, 21, 6)

        // Absent from 5.4.0, present in the 26.x development builds.
        val WAYPOINT_TYPE: NativeType? by lazy {
            runCatching { Play.Server::class.java.getField("TRACKED_WAYPOINT").get(null) as NativeType }.getOrNull()
        }

        // Returns Netty's ByteBuf, which this module does not compile against.
        val CREATE_BUFFER: Method by lazy { PacketContainer::class.java.getMethod("createPacketBuffer") }

        val TYPES: Map<NativeType, PacketType<*>> = mapOf(
            Play.Server.BLOCK_CHANGE to PacketType.BLOCK_CHANGE,
            Play.Server.MULTI_BLOCK_CHANGE to PacketType.MULTI_BLOCK_CHANGE,
            Play.Server.SPAWN_ENTITY to PacketType.SPAWN_ENTITY,
            Play.Server.ENTITY_METADATA to PacketType.ENTITY_METADATA,
            Play.Server.ENTITY_DESTROY to PacketType.DESTROY_ENTITIES,
            Play.Client.CHAT_COMMAND to PacketType.CHAT_COMMAND,
            Play.Client.CHAT_COMMAND_SIGNED to PacketType.CHAT_COMMAND,
            Play.Client.USE_ENTITY to PacketType.INTERACT_ENTITY,
        )

        val NUMBER_FORMAT: EquivalentConverter<WrappedNumberFormat> by lazy { BukkitConverters.getWrappedNumberFormatConverter() }
        val CHAT: EquivalentConverter<WrappedChatComponent> by lazy { BukkitConverters.getWrappedChatComponentConverter() }

        // CraftBlockData is server internals; reached by name so no Sculk class links against it.
        private val craftBlockData: Class<*> by lazy {
            Class.forName("org.bukkit.craftbukkit.block.data.CraftBlockData", true, Bukkit.getServer().javaClass.classLoader)
        }
        val TO_STATE: Method by lazy { craftBlockData.getMethod("getState") }

        // Named fromData up to 1.21.x and createData later; matched by shape, the static factory from a state.
        val FROM_STATE: Method by lazy {
            craftBlockData.methods.first { method ->
                Modifier.isStatic(method.modifiers) &&
                    method.parameterCount == 1 &&
                    method.parameterTypes[0] == TO_STATE.returnType &&
                    BlockData::class.java.isAssignableFrom(method.returnType)
            }
        }
    }
}
