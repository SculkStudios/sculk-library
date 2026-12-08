package studio.sculk.config.admin

import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.config.SculkConfig
import studio.sculk.getOrThrow
import studio.sculk.permission.PermissionCheck
import java.lang.reflect.Proxy
import java.nio.file.Path

/** Who may save through the editor, asked again at every save. */
class ConfigAdminPermissionTest {
    @TempDir
    lateinit var directory: Path

    private var granted = true

    // Answers only what a permission check asks; anything else is a test bug.
    private val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
        when (method.name) {
            "hasPermission" -> granted && args?.first() == NODE
            "isPermissionSet" -> granted && args?.first() == NODE
            "isOp" -> false
            else -> error("the check must not call Player.${method.name}")
        }
    } as Player

    @Test
    fun `staff who lose the permission while the editor is open may no longer save`() {
        val check = PermissionCheck.node(NODE)
        assertTrue(mayEdit(player, check), "allowed when the editor opened")
        granted = false
        assertFalse(mayEdit(player, check), "refused at the next save")
        assertTrue(mayEdit(player, null), "an editor without a permission leaves it to the caller")
    }

    @Test
    fun `a click on a setting the editable filter refuses saves nothing`() {
        val config = SculkConfig.load<ClickSettings>(directory.resolve("shop.yml")).getOrThrow()
        assertNull(applyClick(config, "slots", down = false, large = false, Any()) { it.path != "slots" })
        assertEquals(27, config.value.slots)
    }

    private companion object {
        const val NODE = "shop.admin.config"
    }
}
