package studio.sculk.packet

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.execution.EntityRef
import studio.sculk.execution.WorldKey
import studio.sculk.packet.spi.PacketBackend
import studio.sculk.packet.spi.PacketSink
import studio.sculk.packet.spi.ViewerReach
import studio.sculk.testkit.FakeRuntime
import java.util.UUID

class SendFailureTest {
    private val runtime = FakeRuntime().apply { start() }
    private val rejected = IllegalArgumentException("the wrapper rejects this value")
    private val packets = packetsOver(runtime, runtime.scope, RejectingBackend(rejected))

    @AfterEach
    fun close() = runtime.close()

    @Test
    fun `a backend that cannot build a packet fails the send instead of throwing to the caller`() {
        val failure = packets.send(UUID.randomUUID(), BlockChange(BlockPosition(0, 64, 0), PacketBlock("minecraft:stone")))
        val operationFailed = assertInstanceOf(SculkFailure.OperationFailed::class.java, failure)
        assertSame(rejected, operationFailed.cause)
    }

    private class RejectingBackend(private val failure: RuntimeException) : PacketBackend {
        override val name: String get() = "Rejecting"
        override val types: Set<PacketType<*>> get() = PacketType.ALL.toSet()
        override val teleports: Boolean get() = true

        override fun start(sink: PacketSink): SculkHandle = SculkHandle.once {}

        override fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): Boolean = throw failure

        override fun nextEntityId(world: WorldKey): Int = 1

        override fun world(viewer: UUID): WorldKey? = null

        override fun entity(viewer: UUID): EntityRef? = null

        override fun connection(viewer: UUID): Any? = null

        override fun resendBlocks(viewer: UUID, world: WorldKey, positions: Collection<BlockPosition>) = Unit

        override fun protocolVersion(viewer: UUID): Int? = null

        override fun reach(viewer: UUID): ViewerReach? = null

        override fun kick(viewer: UUID, reason: String) = Unit
    }
}
