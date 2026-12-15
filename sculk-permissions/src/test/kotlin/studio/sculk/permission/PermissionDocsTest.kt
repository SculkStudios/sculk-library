package studio.sculk.permission

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.docs.DocsHistory
import studio.sculk.docs.DocsManifest

@OptIn(SculkExperimental::class)
class PermissionDocsTest {
    @Test
    fun `a group is documented in declaration order with plugin yml defaults and granted children`() {
        val nodes = DocsManifest.build {
            permissions(ShopPermissions, history = mapOf("shop.admin" to DocsHistory(since = "1.2.0")))
        }.permissions
        assertEquals(listOf("shop.buy", "shop.sell", "shop.admin", "shop.*"), nodes.map { it.node })
        assertEquals(listOf("true", "true", "op", "op"), nodes.map { it.default })
        assertEquals(listOf("shop.buy", "shop.sell", "shop.admin"), nodes.last().children)
        assertEquals(DocsHistory(since = "1.2.0"), nodes[2].history)
        assertEquals("Buy from the shop", nodes.first().description)
    }

    @Test
    fun `a denied child is left out and a nobody default reads false`() {
        val muted =
            Permission("chat.muted", default = PermissionDefault.NOBODY, children = mapOf("chat.talk" to false, "chat.read" to true))
        val node = DocsManifest.build { permissions(listOf(muted)) }.permissions.single()
        assertEquals("false", node.default)
        assertEquals(listOf("chat.read"), node.children)
    }
}
