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
import studio.sculk.luckperms.testing.FakeLuckPermsUser
import studio.sculk.permission.Permission
import studio.sculk.permission.PermissionContext
import studio.sculk.permission.PermissionDefault
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds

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
    fun `a permission set through the bridge is read back in its context only`() = runTest {
        val perms = FakeLuckPerms()
        val stored = perms.addUser(steve)
        val nether = PermissionContext.of("world" to "nether")

        assertEquals(true, perms.setPermission(steve, "fly.use", context = nether).getOrThrow())
        val user = perms.user(steve).getOrThrow()

        assertEquals(NodeValue.UNDEFINED, user.value("fly.use"))
        assertTrue(user.inContext(nether).hasPermission("fly.use"))
        assertEquals(listOf(FakeLuckPermsUser.Node("fly.use", true, nether)), stored.nodes)
    }

    @Test
    fun `setting a node again replaces its value and setting it unchanged reports no change`() = runTest {
        val perms = FakeLuckPerms()
        val stored = perms.addUser(steve)

        perms.setPermission(steve, "build", value = true).getOrThrow()
        assertEquals(false, perms.setPermission(steve, "build", value = true).getOrThrow())
        assertEquals(true, perms.setPermission(steve, "build", value = false).getOrThrow())

        assertEquals(listOf(FakeLuckPermsUser.Node("build", false, PermissionContext.EMPTY)), stored.nodes)
    }

    @Test
    fun `a temporary node sits beside a permanent one and replaces only an earlier temporary one`() = runTest {
        val perms = FakeLuckPerms()
        val stored = perms.addUser(steve)

        perms.setPermission(steve, "fly.use").getOrThrow()
        perms.setPermission(steve, "fly.use", expiry = 1.hours).getOrThrow()
        perms.setPermission(steve, "fly.use", expiry = 1.days).getOrThrow()

        assertEquals(listOf(null, 1.days), stored.nodes.map { it.expiry })
    }

    @Test
    fun `unsetting a node removes it in that context whatever its value or expiry`() = runTest {
        val perms = FakeLuckPerms()
        val stored = perms.addUser(steve).set("kit.vip", false, PermissionContext.of("server" to "hub"))
        perms.setPermission(steve, "kit.vip").getOrThrow()
        perms.setPermission(steve, "kit.vip", expiry = 1.days).getOrThrow()

        assertEquals(true, perms.unsetPermission(steve, "kit.vip").getOrThrow())
        assertEquals(false, perms.unsetPermission(steve, "kit.vip").getOrThrow())

        assertEquals(listOf(FakeLuckPermsUser.Node("kit.vip", false, PermissionContext.of("server" to "hub"))), stored.nodes)
    }

    @Test
    fun `a group added through the bridge is inherited until it is removed`() = runTest {
        val perms = FakeLuckPerms()
        perms.groups += "VIP"
        val stored = perms.addUser(steve)
        val user = perms.user(steve).getOrThrow()

        assertEquals(true, perms.addGroup(steve, "vip", expiry = 30.days).getOrThrow())
        assertTrue(user.inherits("vip"))
        assertEquals(listOf(FakeLuckPermsUser.Node("group.vip", true, PermissionContext.EMPTY, 30.days)), stored.nodes)

        assertEquals(true, perms.removeGroup(steve, "VIP").getOrThrow())
        assertFalse(user.inherits("vip"))
        assertEquals(false, perms.removeGroup(steve, "vip").getOrThrow())
    }

    @Test
    fun `a group added for a context is inherited only there`() = runTest {
        val perms = FakeLuckPerms()
        perms.groups += "builder"
        perms.addUser(steve)
        val creative = PermissionContext.of("world" to "creative")

        perms.addGroup(steve, "builder", context = creative).getOrThrow()
        val user = perms.user(steve).getOrThrow()

        assertFalse(user.inherits("builder"))
        assertTrue(user.inContext(creative).inherits("builder"))
    }

    @Test
    fun `adding a group LuckPerms does not have is refused and changes nothing`() = runTest {
        val perms = FakeLuckPerms()
        val stored = perms.addUser(steve)

        val failure = assertInstanceOf(SculkFailure.InvalidInput::class.java, perms.addGroup(steve, "ghost"))
        assertEquals("LuckPerms group", failure.location)
        assertTrue(stored.nodes.isEmpty())
    }

    @Test
    fun `a blank node, a node with a space or an expiry under a second is invalid input`() = runTest {
        val perms = FakeLuckPerms()
        perms.addUser(steve)

        assertInstanceOf(SculkFailure.InvalidInput::class.java, perms.setPermission(steve, " "))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, perms.unsetPermission(steve, "fly use"))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, perms.setPermission(steve, "fly.use", expiry = 500.milliseconds))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, perms.addGroup(steve, "default", expiry = Duration.ZERO))
    }

    @Test
    fun `a failed save is reported and leaves the user unchanged`() = runTest {
        val perms = FakeLuckPerms()
        val stored = perms.addUser(steve)
        perms.failWrites = SculkFailure.OperationFailed("save LuckPerms user", IllegalStateException("storage offline"))

        assertInstanceOf(SculkFailure.OperationFailed::class.java, perms.setPermission(steve, "fly.use"))
        assertInstanceOf(SculkFailure.OperationFailed::class.java, perms.addGroup(steve, "default"))
        assertTrue(stored.nodes.isEmpty())
    }

    @Test
    fun `writing to a user the fake does not hold fails instead of inventing one`() = runTest {
        assertInstanceOf(SculkFailure.OperationFailed::class.java, FakeLuckPerms().setPermission(steve, "fly.use"))
    }

    @Test
    fun `node values convert to booleans with undefined as null`() {
        assertEquals(true, NodeValue.TRUE.asBoolean())
        assertEquals(false, NodeValue.FALSE.asBoolean())
        assertNull(NodeValue.UNDEFINED.asBoolean())
    }
}
