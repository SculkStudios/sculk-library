package studio.sculk.inventory

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.item.ItemSpec
import studio.sculk.item.item
import studio.sculk.text.Text
import studio.sculk.text.Theme

class IconCacheTest {
    private var builds = 0
    private val cache = IconCache(capacity = 4) { spec: ItemSpec, text: Text, resolver: TagResolver ->
        builds++
        text.render(checkNotNull(spec.name), resolver)
    }
    private val offer = item(Material.EMERALD) { name = "<primary>Offer" }
    private val balance = item(Material.GOLD_INGOT) { name = "<primary>You have <coins> coins" }

    private fun plain(component: Component?): String = PlainTextComponentSerializer.plainText().serialize(checkNotNull(component))

    private fun coins(amount: Int): TagResolver = Placeholder.unparsed("coins", amount.toString())

    @Test
    fun `an icon that shows no placeholder is built once and then served`() {
        repeat(3) { cache.icon(offer, Text.DEFAULT, TagResolver.empty()) }
        cache.icon(offer, Text.DEFAULT, coins(5))
        assertEquals(1, builds)
    }

    @Test
    fun `an icon that shows a placeholder is built every time, so it is never stale`() {
        assertEquals("You have 5 coins", plain(cache.icon(balance, Text.DEFAULT, coins(5))))
        assertEquals("You have 6 coins", plain(cache.icon(balance, Text.DEFAULT, coins(6))))
        assertEquals(2, builds)
        assertEquals(0, cache.size)
    }

    @Test
    fun `a cached icon is rebuilt for a resolver that has a tag its render asked about`() {
        cache.icon(offer, Text.DEFAULT, TagResolver.empty())
        val overridden = cache.icon(offer, Text.DEFAULT, Placeholder.unparsed("primary", "Cheap "))
        assertEquals("Cheap Offer", plain(overridden))
        assertEquals(2, builds)
    }

    @Test
    fun `each text keeps icons of its own, as a theme changes how an icon looks`() {
        cache.icon(offer, Text.DEFAULT, TagResolver.empty())
        cache.icon(offer, Text(Theme.DEFAULT), TagResolver.empty())
        assertEquals(2, builds)
    }

    @Test
    fun `the cache holds at most its capacity`() {
        repeat(10) { index -> cache.icon(item(Material.EMERALD) { name = "Offer $index" }, Text.DEFAULT, TagResolver.empty()) }
        assertTrue(cache.size <= 4, "holds ${cache.size}")
    }
}
