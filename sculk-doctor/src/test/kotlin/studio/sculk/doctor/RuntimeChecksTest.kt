package studio.sculk.doctor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.command.command
import studio.sculk.diagnostics.DoctorCatalogue
import studio.sculk.diagnostics.Finding
import studio.sculk.diagnostics.FindingAudience
import studio.sculk.diagnostics.Severity
import studio.sculk.doctor.testing.FakeFactSource
import studio.sculk.getOrThrow
import studio.sculk.runtime.PlatformInfo
import studio.sculk.version.MinecraftVersion
import kotlin.time.Duration.Companion.seconds

class RuntimeChecksTest {
    private val anchors = TestedAnchors(
        sculkVersion = "6.0.0",
        paper = listOf(TestedAnchors.Anchor("1.21.4", 232, 21), TestedAnchors.Anchor("26.3", 273, 25)),
        folia = TestedAnchors.Anchor("26.3", 30, 25),
        canvas = TestedAnchors.Anchor("26.3", 1058, 25),
        velocity = TestedAnchors.Anchor("4.3.1", 45, 25),
        plugins = mapOf(
            "LuckPerms" to "5.5.93",
            "MiniPlaceholders" to "3.2.0",
            "MiniPlaceholders-Java21" to "3.1.0",
            "packetevents" to "2.15.0",
        ),
        modules = listOf("sculk-core", "sculk-paper"),
    )
    private val catalogue = RuntimeChecks.catalogue(anchors)
    private val healthy = FakeFactSource.healthyPaper()

    private fun findings(facts: RuntimeFacts): List<Finding> = catalogue.flatMap { it.run(facts) }

    private fun only(facts: RuntimeFacts, id: String): List<Finding> = findings(facts).also { all ->
        assertTrue(all.all { it.checkId == id }, "expected only $id findings, got $all")
    }

    private fun minecraft(text: String) = MinecraftVersion.parse(text).getOrThrow()

    @Test
    fun `a custom finding retains its audience through copies and redaction`() {
        val owner = Finding("shop:stock", Severity.INFO, "Stock is low", "Restock")
        assertEquals(FindingAudience.SERVER_OWNER, owner.audience)
        val developer = owner.copy(audience = FindingAudience.DEVELOPER, message = "token=private")
        val masked = Redactor.default.finding(developer)
        assertEquals(FindingAudience.DEVELOPER, masked.audience)
        assertEquals("token=<redacted>", masked.message)
    }

    @Test
    fun `owner views can omit command and packaging advice while keeping missing plugins`() {
        val spec = command("shop") { literal("reset") { executes {} } }
        val facts = healthy.copy(commands = listOf(spec), modules = healthy.modules + ModuleCopy("sculk-vault", "6.0.0"))
        val all = findings(facts)
        assertEquals(listOf("SD107"), all.filter { it.audience == FindingAudience.SERVER_OWNER }.map { it.checkId })
        assertEquals(listOf("SD110", "SD110"), all.filter { it.audience == FindingAudience.DEVELOPER }.map { it.checkId })
    }

    @Test
    fun `an executable confirm child covers the bare explanation but not another destructive path`() {
        val spec = command("admin") {
            permission = "admin.manage"
            literal("reset") {
                executes {}
                literal("confirm") { executes {} }
            }
            literal("wipe") {
                executes {}
                literal("confirm") { executes {} }
                literal("all") { executes {} }
            }
        }
        assertEquals(listOf("/admin wipe"), only(healthy.copy(commands = listOf(spec)), "SD110").map { it.subject })
    }

    @Test
    fun `the catalogue has unique runtime ids in order, each with a docs anchor`() {
        val ids = catalogue.map { it.id }
        assertEquals((101..110).map { "SD$it" }, ids)
        assertTrue(ids.all(DoctorCatalogue::isRuntimeId))
        assertEquals("https://docs.sculk.studio/guides/doctor/#sd104", catalogue[3].docsUrl)
    }

    @Test
    fun `a healthy Paper server at a tested anchor has no findings`() {
        assertEquals(emptyList<Finding>(), findings(healthy))
        assertEquals(emptyList<Finding>(), findings(FakeFactSource.healthyVelocity()))
    }

    @Test
    fun `a server on an older Java than the plugin was compiled for is an error`() {
        val facts = healthy.copy(plugin = healthy.plugin.copy(classFileJava = 25), server = healthy.server.copy(javaVersion = 21))
        val found = only(facts, "SD101").single()
        assertEquals(Severity.ERROR, found.severity)
        assertTrue("compiled for Java 25" in found.message, found.message)
    }

    @Test
    fun `a 26 server on Java 21 is an error even for a plugin compiled for 21`() {
        val facts = healthy.copy(server = healthy.server.copy(javaVersion = 21))
        assertEquals(Severity.ERROR, only(facts, "SD101").single().severity)
    }

    @Test
    fun `a server below the floor is an error and one above every anchor a warning`() {
        val old = healthy.copy(
            server = healthy.server.copy(minecraft = minecraft("1.21.1"), javaVersion = 21),
            plugin = healthy.plugin.copy(apiVersion = null),
        )
        assertEquals(Severity.ERROR, only(old, "SD102").single().severity)
        val new = healthy.copy(server = healthy.server.copy(minecraft = minecraft("26.4")))
        assertEquals(Severity.WARNING, only(new, "SD102").single().severity)
    }

    @Test
    fun `a supported version that is not an anchor, or an older build of one, is a note`() {
        val between = healthy.copy(server = healthy.server.copy(minecraft = minecraft("26.2"), build = 135))
        assertEquals(Severity.INFO, only(between, "SD102").single().severity)
        val olderBuild = healthy.copy(server = healthy.server.copy(build = 200))
        assertTrue("build 273" in only(olderBuild, "SD102").single().message)
        assertTrue(".md" !in only(olderBuild, "SD102").single().fix)
    }

    @Test
    fun `a server outside the plugin's declared range is an error`() {
        val facts = healthy.copy(options = DoctorOptions(supportedMinecraft = minecraft("1.21.4")..minecraft("1.21.11")))
        assertEquals(Severity.ERROR, only(facts, "SD102").single().severity)
    }

    @Test
    fun `a proxy of another major version is a warning`() {
        val proxy = FakeFactSource.healthyVelocity()
        val facts = proxy.copy(server = proxy.server.copy(proxyVersion = "3.4.0-SNAPSHOT (git-abc-b500)"))
        assertEquals(Severity.WARNING, only(facts, "SD102").single().severity)
    }

    @Test
    fun `a regionized server and a plugin without folia-supported is an error`() {
        val folia = ServerFacts(PlatformInfo.Kind.FOLIA, "Folia 26.3", minecraft("26.3"), 30, null, 25)
        val facts = healthy.copy(server = folia, plugin = healthy.plugin.copy(foliaSupported = false))
        assertEquals("SD103", only(facts, "SD103").single().checkId)
        assertTrue(".md" !in only(facts, "SD103").single().fix)
        assertEquals(emptyList<Finding>(), findings(facts.copy(plugin = healthy.plugin)))
    }

    @Test
    fun `plugins exposing unrelocated Sculk or Kotlin at different versions are a warning, unknown versions are not compared`() {
        val plugins = listOf(
            InstalledPlugin("A", "1", enabled = true, sculkVersion = "6.0.0", kotlinVersion = "2.4.21"),
            InstalledPlugin("B", "1", enabled = true, sculkVersion = "6.1.0", kotlinVersion = InstalledPlugin.UNKNOWN),
            InstalledPlugin("C", "1", enabled = false, kotlinVersion = "2.2.0"),
        )
        val found = only(healthy.copy(plugins = plugins), "SD104").single()
        assertTrue("6.0.0 in A; 6.1.0 in B" in found.message, found.message)
    }

    @Test
    fun `Sculk modules from two releases in one plugin are an error that names each`() {
        val modules = healthy.modules + ModuleCopy("sculk-text", "6.1.0")
        val found = only(healthy.copy(modules = modules), "SD105").single()
        assertEquals(Severity.ERROR, found.severity)
        assertTrue("6.1.0: sculk-text" in found.message, found.message)
        assertTrue("resolves to 6.0.0" in found.fix, found.fix)
    }

    @Test
    fun `packet modules without a backend plugin warn, and error when packets are required`() {
        val modules = healthy.modules + listOf(ModuleCopy("sculk-npcs-packets", "6.0.0"), ModuleCopy("sculk-packets-packetevents", "6.0.0"))
        val missing = healthy.copy(modules = modules)
        assertTrue("no backend plugin is enabled" in only(missing, "SD106").single().message)
        assertEquals(FindingAudience.SERVER_OWNER, only(missing, "SD106").single().audience)
        assertEquals(Severity.ERROR, only(missing.copy(options = DoctorOptions(packetsRequired = true)), "SD106").single().severity)
        val installed = missing.copy(plugins = missing.plugins + InstalledPlugin("packetevents", "2.15.0", enabled = true))
        assertEquals(emptyList<Finding>(), findings(installed))
    }

    @Test
    fun `packet modules without any backend module say which module to add`() {
        val facts = healthy.copy(modules = healthy.modules + ModuleCopy("sculk-packets-api", "6.0.0"))
        assertTrue("sculk-packets-packetevents" in only(facts, "SD106").single().fix)
        assertEquals(FindingAudience.DEVELOPER, only(facts, "SD106").single().audience)
    }

    @Test
    fun `an integration whose plugin is absent warns, or errors when required`() {
        val facts = healthy.copy(modules = healthy.modules + ModuleCopy("sculk-luckperms", "6.0.0"))
        val optional = only(facts, "SD107").single()
        assertEquals(Severity.WARNING, optional.severity)
        assertTrue("LuckPerms is not installed" in optional.message, optional.message)
        assertEquals("sculk-luckperms", optional.subject)
        assertEquals("integration-absent", optional.kind)
        val required = facts.copy(options = DoctorOptions(requiredIntegrations = setOf("sculk-luckperms")))
        assertEquals(Severity.ERROR, only(required, "SD107").single().severity)
    }

    @Test
    fun `an absent integration the plugin lists as optional is a note, not a warning`() {
        val facts = healthy.copy(
            modules = healthy.modules + ModuleCopy("sculk-luckperms", "6.0.0") + ModuleCopy("sculk-vault", "6.0.0"),
            plugin = healthy.plugin.copy(optionalDependencies = setOf("luckperms")),
            options = DoctorOptions(optionalIntegrations = setOf("sculk-vault")),
        )
        val found = only(facts, "SD107")
        assertEquals(listOf(Severity.INFO, Severity.INFO), found.map { it.severity })
        assertEquals(setOf("sculk-luckperms", "sculk-vault"), found.mapNotNull { it.subject }.toSet())
        assertTrue(found.all { it.kind == "integration-optional" })
    }

    @Test
    fun `a required integration stays an error even when the metadata lists it as optional`() {
        val facts = healthy.copy(
            modules = healthy.modules + ModuleCopy("sculk-luckperms", "6.0.0"),
            plugin = healthy.plugin.copy(optionalDependencies = setOf("LuckPerms")),
            options = DoctorOptions(requiredIntegrations = setOf("sculk-luckperms"), optionalIntegrations = setOf("sculk-luckperms")),
        )
        assertEquals(Severity.ERROR, only(facts, "SD107").single().severity)
    }

    @Test
    fun `an optional integration whose plugin is installed but disabled still warns`() {
        val facts = healthy.copy(
            modules = healthy.modules + ModuleCopy("sculk-luckperms", "6.0.0"),
            plugins = healthy.plugins + InstalledPlugin("LuckPerms", "5.5.0", enabled = false),
            options = DoctorOptions(optionalIntegrations = setOf("sculk-luckperms")),
        )
        assertEquals("integration-disabled", only(facts, "SD107").single().kind)
    }

    @Test
    fun `a finding made with four arguments has no subject and no kind`() {
        val finding = Finding("SD101", Severity.ERROR, "message", "fix")
        assertEquals(null, finding.subject)
        assertEquals(null, finding.kind)
        assertEquals(Finding("SD101", Severity.ERROR, "message", "fix", subject = null, kind = null), finding)
    }

    @Test
    fun `a required integration module the plugin does not carry is an error`() {
        val facts = healthy.copy(options = DoctorOptions(requiredIntegrations = setOf("sculk-vault")))
        assertTrue("sculk-vault" in only(facts, "SD107").single().message)
    }

    @Test
    fun `an integration plugin older than the tested version warns, and a variant pin counts for its plugin`() {
        val modules = healthy.modules + listOf(ModuleCopy("sculk-luckperms", "6.0.0"), ModuleCopy("sculk-miniplaceholders", "6.0.0"))
        val plugins = healthy.plugins + listOf(
            InstalledPlugin("LuckPerms", "5.4.100", enabled = true),
            InstalledPlugin("MiniPlaceholders", "3.1.0", enabled = true),
        )
        val found = only(healthy.copy(modules = modules, plugins = plugins), "SD107").single()
        assertTrue("LuckPerms 5.4.100 is older than 5.5.93" in found.message, found.message)
        assertTrue("tested with 5.5.93 up to 6" in found.message, found.message)
    }

    @Test
    fun `an integration plugin of a newer major than the tested range warns, and a newer minor does not`() {
        val modules = healthy.modules + ModuleCopy("sculk-luckperms", "6.0.0")
        val newMajor = healthy.copy(modules = modules, plugins = healthy.plugins + InstalledPlugin("LuckPerms", "6.0.1", enabled = true))
        val found = only(newMajor, "SD107").single()
        assertEquals(Severity.WARNING, found.severity)
        assertTrue("newer major version" in found.message && "5.5.93 up to 6" in found.message, found.message)
        assertTrue("IncompatibleIntegration" in found.fix, found.fix)
        val newMinor = healthy.copy(modules = modules, plugins = healthy.plugins + InstalledPlugin("LuckPerms", "5.6.0", enabled = true))
        assertEquals(emptyList<Finding>(), findings(newMinor))
    }

    @Test
    fun `an installed but disabled integration plugin is reported, matched without case`() {
        val facts = healthy.copy(
            modules = healthy.modules + ModuleCopy("sculk-luckperms", "6.0.0"),
            plugins = healthy.plugins + InstalledPlugin("luckperms", "5.5.93", enabled = false),
        )
        assertTrue("not enabled" in only(facts, "SD107").single().message)
    }

    @Test
    fun `every plugin jar that did not load is reported with its libraries`() {
        val facts = healthy.copy(
            unloadedPlugins = listOf(UnloadedPlugin("Shop.jar", "Shop", libraries = 2), UnloadedPlugin("broken.jar", null)),
        )
        val found = only(facts, "SD108")
        assertEquals(2, found.size)
        assertTrue("download 2 libraries" in found[0].message)
    }

    @Test
    fun `a word that destroys or reloads needs a permission, a destructive one a confirmation, and every branch something to run`() {
        val shop = command("shop") {
            executes {}
            literal("reload") { executes {} }
            literal("reset") {
                permission = "shop.admin"
                executes {}
            }
            literal("wipe") {
                permission = "shop.admin"
                confirm(10.seconds)
                executes {}
            }
            literal("open") {
                literal("now") { executes {} }
            }
            literal("empty") {}
        }
        val found = only(healthy.copy(commands = listOf(shop)), "SD110")
        assertEquals(
            listOf(
                Severity.WARNING to "/shop reload runs for anyone, but 'reload' changes or reloads what every player relies on.",
                Severity.INFO to "/shop reset runs at once, without asking the sender to confirm.",
                Severity.WARNING to "/shop empty leads nowhere: it has nothing to run and nothing after it.",
            ),
            found.map { it.severity to it.message },
        )
    }

    @Test
    fun `a logged warning that quotes a secret is reported with the secret masked`() {
        val facts = healthy.copy(loggedWarnings = listOf("[Shop] Bad webhook https://discord.com/api/webhooks/1/token-here"))
        val found = only(facts, "SD109").single()
        assertEquals("The server logged: [Shop] Bad webhook <redacted>", found.message)
    }

    @Test
    fun `logged warnings are reported up to five, then summarised`() {
        val facts = healthy.copy(loggedWarnings = (1..7).map { "line $it" })
        val found = only(facts, "SD109")
        assertEquals(6, found.size)
        assertTrue("2 more" in found.last().message)
    }
}
