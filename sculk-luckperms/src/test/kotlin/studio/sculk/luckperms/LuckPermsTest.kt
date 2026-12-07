package studio.sculk.luckperms

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow
import studio.sculk.luckperms.testing.FakeLuckPerms
import studio.sculk.permission.Permission
import studio.sculk.permission.PermissionContext
import studio.sculk.permission.PermissionDefault
import java.util.UUID

class LuckPermsTest {
    private val steve = UUID.fromString("00000000-0000-0000-0000-000000000001")

    @Test
    fun `without the LuckPerms plugin the bridge reports a missing integration`() {
        val failure = assertInstanceOf(SculkFailure.MissingIntegration::class.java, luckPerms())
        assertEquals("LuckPerms", failure.integration)
    }

    @Test
    fun `a node set for a context applies only where the context matches`() = runTest {
        val perms = FakeLuckPerms(PermissionContext.of("server" to "lobby"))
        perms.addUser(steve, "Steve").set("fly.use", true, PermissionContext.of("world" to "nether"))
        val user = perms.user(steve).getOrThrow()

        assertEquals(NodeValue.UNDEFINED, user.value("fly.use"))
        assertEquals(NodeValue.TRUE, user.inContext(PermissionContext.of("world" to "nether")).value("fly.use"))
        assertEquals(listOf(steve), perms.loads)
    }

    @Test
    fun `a narrower context wins over a broader one`() = runTest {
        val perms = FakeLuckPerms()
        perms.addUser(steve).set("build", true).set("build", false, PermissionContext.of("world" to "spawn"))
        val user = perms.user(steve).getOrThrow()

        assertTrue(user.hasPermission("build"))
        assertFalse(user.inContext(PermissionContext.of("world" to "spawn")).hasPermission("build"))
    }

    @Test
    fun `an unset descriptor falls back to its default for a non-operator`() = runTest {
        val perms = FakeLuckPerms()
        perms.addUser(steve)
        val user = perms.user(steve).getOrThrow()

        assertTrue(user.hasPermission(Permission("shop.buy", default = PermissionDefault.EVERYONE)))
        assertFalse(user.hasPermission(Permission("shop.admin", default = PermissionDefault.OPERATORS)))
    }

    @Test
    fun `meta, affixes and groups read per context`() = runTest {
        val perms = FakeLuckPerms()
        perms.addUser(steve, primaryGroup = "vip").setMeta("rank", "gold").setAffixes("[VIP] ", null).groups += "builder"
        val user = perms.user(steve).getOrThrow()

        assertEquals("gold", user.meta("rank"))
        assertEquals("[VIP] ", user.prefix)
        assertNull(user.suffix)
        assertTrue(user.inherits("VIP"))
        assertTrue(user.inherits("builder"))
        assertFalse(user.inherits("admin"))
    }

    @Test
    fun `only an online user has contexts and is loaded without a storage read`() = runTest {
        val perms = FakeLuckPerms(PermissionContext.of("server" to "lobby"))
        val online = UUID.randomUUID()
        perms.addUser(online, online = true, context = PermissionContext.of("world" to "world"))
        perms.addUser(steve)

        assertEquals(PermissionContext.of("server" to "lobby", "world" to "world"), perms.contexts(online).getOrThrow())
        assertInstanceOf(SculkFailure.InvalidInput::class.java, perms.contexts(steve))
        assertNull(perms.loadedUser(steve))
    }

    @Test
    fun `loading a user the fake does not hold fails instead of inventing one`() = runTest {
        assertInstanceOf(SculkFailure.OperationFailed::class.java, FakeLuckPerms().user(steve))
    }

    @Test
    fun `node values convert to booleans with undefined as null`() {
        assertEquals(true, NodeValue.TRUE.asBoolean())
        assertEquals(false, NodeValue.FALSE.asBoolean())
        assertNull(NodeValue.UNDEFINED.asBoolean())
    }
}
