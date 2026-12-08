package studio.sculk.resourcepack.velocity

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import studio.sculk.resourcepack.PackDescriptor
import studio.sculk.resourcepack.PackIds
import studio.sculk.resourcepack.Sha1
import java.net.URI

class HeldPacksTest {
    private val pack = PackDescriptor(PackIds.proxy("network", "ui"), URI.create("https://example.com/ui.zip"), Sha1.of(byteArrayOf(1)))
    private val other = Sha1.of(byteArrayOf(2)).hex

    @Test
    fun `a player holding nothing can be offered any pack`() {
        assertNull(clash(pack, emptyList()))
    }

    @Test
    fun `an id a backend sent is refused, applied or pending`() {
        assertEquals(Clash.BackendId, clash(pack, listOf(HeldPack(pack.id, other, fromBackend = true, applied = true))))
        assertEquals(Clash.BackendId, clash(pack, listOf(HeldPack(pack.id, null, fromBackend = true, applied = false))))
    }

    @Test
    fun `the same proxy pack already applied is loaded, not offered again`() {
        assertEquals(Clash.AlreadyLoaded, clash(pack, listOf(HeldPack(pack.id, pack.sha1.hex, fromBackend = false, applied = true))))
    }

    @Test
    fun `applied content under another id is refused, since Velocity will not send it twice`() {
        val backend = PackIds.server("lobby", "ui")
        assertEquals(Clash.SameContent(backend), clash(pack, listOf(HeldPack(backend, pack.sha1.hex, fromBackend = true, applied = true))))
    }

    @Test
    fun `pending packs and new content under the same id are offered`() {
        assertNull(clash(pack, listOf(HeldPack(pack.id, pack.sha1.hex, fromBackend = false, applied = false))))
        assertNull(clash(pack, listOf(HeldPack(pack.id, other, fromBackend = false, applied = true))))
    }
}
