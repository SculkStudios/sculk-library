package studio.sculk.resourcepack.testing

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import studio.sculk.SculkResult
import studio.sculk.getOrThrow
import studio.sculk.resourcepack.JoinPack
import studio.sculk.resourcepack.PackState
import studio.sculk.resourcepack.RequiredPackPolicy
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

class FakeResourcePacksTest {
    private val player = UUID.randomUUID()

    @Test
    fun `a connecting player is offered the join packs and the test answers for the client`() = runTest {
        val host = FakePackHost()
        val hosted = host.publish("ui", byteArrayOf(1, 2, 3)).getOrThrow()
        val join = JoinPack(hosted.descriptor("Shop", required = true), RequiredPackPolicy.Kick("<red>Needed"))
        val packs = FakeResourcePacks(listOf(join))
        val stack = packs.connect(player)
        val attempt = stack.attempts.single()
        stack.answer(join.pack.id, PackState.ACCEPTED, PackState.DOWNLOADED, PackState.LOADED)
        assertEquals(SculkResult.success(PackState.LOADED), attempt.await(1.seconds))
        assertArrayEquals(byteArrayOf(1, 2, 3), host.served(hosted.url))
    }

    @Test
    fun `the fake ignores out-of-order answers as a server does`() = runTest {
        val packs = FakeResourcePacks()
        val stack = packs.connect(player)
        val pack = FakePackHost().publish("a", byteArrayOf(9)).getOrThrow().descriptor("Shop")
        stack.offer(pack)
        stack.answer(pack.id, PackState.ACCEPTED)
        assertFalse(stack.answer(pack.id, PackState.DECLINED))
        assertThrows(IllegalArgumentException::class.java) { stack.answer(UUID.randomUUID(), PackState.LOADED) }
    }

    @Test
    fun `a new offer discards the old attempt and leaving ends the rest`() = runTest {
        val packs = FakeResourcePacks()
        val stack = packs.connect(player)
        val pack = FakePackHost().publish("a", byteArrayOf(9)).getOrThrow().descriptor("Shop")
        val first = stack.offer(pack)
        val second = stack.offer(pack)
        assertEquals(PackState.DISCARDED, first.state)
        packs.disconnect(player)
        assertEquals(PackState.DISCONNECTED, second.state)
        assertNull(packs.stack(player))
        assertFalse(stack.remove(pack.id))
        assertEquals(PackState.DISCONNECTED, stack.offer(pack).state)
    }
}
