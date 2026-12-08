@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import kotlinx.coroutines.test.runTest
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import studio.sculk.item.testing.FakeHeadResolver
import studio.sculk.registry.RegistryNames
import java.util.Base64
import java.util.UUID

class HeadsTest {
    private val hash = "e3fc52264d8ad9e654f415bef01a23947edbccccf649373289bea4d149541f70"
    private val notch = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5")

    @Test
    fun `names and UUIDs parse to profiles without a lookup`() {
        assertEquals(Profile(name = "Notch"), Heads.parse(" Notch ").getOrThrow())
        assertEquals(Profile(uuid = notch), Heads.parse("069a79f4-44e9-4726-a5be-fca90e38aaf5").getOrThrow())
        assertEquals(Profile(uuid = notch), Heads.parse("069a79f444e94726a5befca90e38aaf5").getOrThrow())
    }

    @Test
    fun `a skin URL, its bare hash and its Base64 texture are the same head`() {
        val url = Heads.parse("http://textures.minecraft.net/texture/$hash").getOrThrow()
        assertEquals(url, Heads.parse("https://textures.minecraft.net/texture/$hash").getOrThrow())
        assertEquals(url, Heads.parse(hash).getOrThrow())
        val texture = checkNotNull(url.texture)
        assertEquals(url, Heads.parse(texture).getOrThrow())
        assertTrue(String(Base64.getDecoder().decode(texture)).contains("textures.minecraft.net/texture/$hash"))
    }

    @Test
    fun `skins on other hosts and unreadable text are refused`() {
        assertTrue(Heads.parse("https://evil.example/texture/$hash") is SculkFailure)
        assertTrue(Heads.parse("not a head at all") is SculkFailure)
        assertTrue(Heads.parse(Base64.getEncoder().encodeToString("{}".toByteArray())) is SculkFailure)
    }

    @Test
    fun `write gives the text parse reads back, and nothing for a signed texture`() {
        listOf("Notch", notch.toString(), "https://textures.minecraft.net/texture/$hash").forEach { text ->
            val profile = Heads.parse(text).getOrThrow()
            assertEquals(text, Heads.write(profile))
            assertEquals(profile, Heads.parse(checkNotNull(Heads.write(profile))).getOrThrow())
        }
        assertNull(Heads.write(Profile(texture = "abc", signature = "sig")))
    }

    @Test
    fun `a head in an item section round-trips through configuration`() {
        val names: (io.papermc.paper.registry.RegistryKey<*>) -> RegistryNames = { RegistryNames.of(it.key(), emptyList()) }
        val spec = ItemConfig.read(mapOf("material" to "player_head", "skull" to "Notch"), names).getOrThrow()
        assertEquals(item(Material.PLAYER_HEAD) { profile = Profile(name = "Notch") }, spec)
        assertEquals("Notch", ItemConfig.write(spec).getOrThrow()["head"])
        assertTrue(ItemConfig.write(item(Material.PLAYER_HEAD) { profile = Profile(texture = "a", signature = "b") }) is SculkFailure)
    }

    @Test
    fun `the fake resolves the players it knows and refuses the rest`() = runTest {
        val known = Profile("Notch", notch, "texture", "signature")
        val heads = FakeHeadResolver(listOf(known))
        assertEquals(known, heads.resolve(Profile(name = "notch")).getOrThrow())
        assertEquals(known, heads.resolve(Profile(uuid = notch)).getOrThrow())
        assertTrue(heads.resolve(Profile(name = "Nobody")) is SculkFailure.InvalidInput)
        assertEquals(3, heads.asked.size)
    }
}
