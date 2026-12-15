@file:OptIn(SculkExperimental::class)
// The check drives the legacy Vault 1 Economy API, deprecated upstream, on purpose.
@file:Suppress("DEPRECATION")

package studio.sculk.itest.integrations

import io.github.miniplaceholders.api.Expansion
import io.github.miniplaceholders.api.MiniPlaceholders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.future.await
import me.clip.placeholderapi.PlaceholderAPI
import me.clip.placeholderapi.expansion.PlaceholderExpansion
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.identity.Identity
import net.kyori.adventure.pointer.Pointers
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.ComponentIteratorType
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import net.luckperms.api.LuckPermsProvider
import net.luckperms.api.node.types.MetaNode
import net.luckperms.api.node.types.PermissionNode
import net.luckperms.api.node.types.PrefixNode
import org.bukkit.OfflinePlayer
import org.bukkit.plugin.ServicePriority
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.craftengine.craftEngineItems
import studio.sculk.execution.delayTicks
import studio.sculk.execution.withGlobal
import studio.sculk.floodgate.bedrockPlayers
import studio.sculk.getOrThrow
import studio.sculk.itest.harness.Scenarios
import studio.sculk.luckperms.NodeValue
import studio.sculk.luckperms.luckPerms
import studio.sculk.miniplaceholders.miniPlaceholders
import studio.sculk.paper.SculkPaperPlugin
import studio.sculk.permission.Permission
import studio.sculk.permission.PermissionContext
import studio.sculk.permission.PermissionDefault
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholderapi.placeholderApi
import studio.sculk.spark.serverMetrics
import studio.sculk.text.Text
import studio.sculk.vault.EconomyApi
import studio.sculk.vault.EconomyFailure
import studio.sculk.vault.economy
import studio.sculk.viaversion.clientVersions
import studio.sculk.worldedit.WorldEditEngine
import java.io.File
import java.math.BigDecimal
import java.util.UUID
import net.milkbowl.vault.economy.Economy as LegacyEconomy
import net.milkbowl.vault2.economy.Economy as UnlockedEconomy

/**
 * Drives every integration module against the real plugins installed beside it: LuckPerms,
 * VaultUnlocked with two test providers, PlaceholderAPI, MiniPlaceholders, Floodgate, ViaVersion and
 * the spark Paper bundles, CraftEngine, and WorldEdit or FastAsyncWorldEdit. No client joins; what
 * needs a player is covered by unit tests. Nexo, Oraxen and ItemsAdder are paid and never
 * downloaded, so only their unit tests and compile-time API cover them. Writes
 * `results.properties` and stops the server.
 */
class IntegrationsCheckPlugin : SculkPaperPlugin() {
    private val results = Scenarios()
    private val plain = PlainTextComponentSerializer.plainText()
    private val text = Text.DEFAULT

    override suspend fun start() {
        sculk.scope.launch {
            delayTicks(20)
            try {
                withGlobal {
                    check("luckperms") { luckPermsChecks() }
                    check("vault") { vaultChecks() }
                    check("placeholderapi") { placeholderApiChecks() }
                    check("miniplaceholders") { miniPlaceholdersChecks() }
                    check("floodgate") { floodgateChecks() }
                    check("viaversion") { viaVersionChecks() }
                    check("spark") { sparkChecks() }
                    val world = WorldChecks(sculk, server.worlds.first(), dataFolder.toPath(), System.getProperty("sculk.itest.platform") == "FOLIA", results)
                    check("craftengine") { world.craftEngine(craftEngineItems(sculk).getOrThrow()) }
                    check("worldedit") { world.worldEdit(expectedWorldEdit()) }
                }
            } finally {
                results.write(File(dataFolder, "results.properties"))
                server.shutdown()
            }
        }
    }

    private suspend fun luckPermsChecks() {
        val bridge = luckPerms().getOrThrow()
        val id = UUID.randomUUID()
        val api = LuckPermsProvider.get()
        api.userManager.modifyUser(id) { user ->
            user.data().add(PermissionNode.builder("sculk.itest.fly").value(true).withContext("world", "itest_nether").build())
            user.data().add(PermissionNode.builder("sculk.itest.denied").value(false).build())
            user.data().add(MetaNode.builder("rank", "gold").build())
            user.data().add(PrefixNode.builder("[T] ", 100).build())
        }.await()
        api.userManager.getUser(id)?.let(api.userManager::cleanupUser)

        val user = bridge.user(id).getOrThrow()
        record("luckperms-loads-an-offline-user-and-resumes-on-the-caller", server.isGlobalTickThread && user.uniqueId == id) {
            "global thread ${server.isGlobalTickThread}, user ${user.uniqueId}"
        }
        val nether = user.inContext(PermissionContext.of("world" to "itest_nether"))
        record(
            "luckperms-node-values-follow-contexts",
            user.value("sculk.itest.fly") == NodeValue.UNDEFINED && nether.value("sculk.itest.fly") == NodeValue.TRUE &&
                user.value("sculk.itest.denied") == NodeValue.FALSE,
        ) { "plain ${user.value("sculk.itest.fly")}, nether ${nether.value("sculk.itest.fly")}, denied ${user.value("sculk.itest.denied")}" }
        record("luckperms-meta-prefix-and-groups", user.meta("rank") == "gold" && user.prefix == "[T] " && user.inherits("default")) {
            "meta ${user.meta("rank")}, prefix ${user.prefix}, primary ${user.primaryGroup}"
        }
        val everyone = Permission("sculk.itest.everyone", default = PermissionDefault.EVERYONE)
        val operators = Permission("sculk.itest.operators", default = PermissionDefault.OPERATORS)
        record("luckperms-unset-descriptor-uses-its-default", user.hasPermission(everyone) && !user.hasPermission(operators)) {
            "everyone ${user.hasPermission(everyone)}, operators ${user.hasPermission(operators)}"
        }
        record("luckperms-offline-player-has-no-live-contexts", bridge.contexts(UUID.randomUUID()) is SculkFailure.InvalidInput) {
            "${bridge.contexts(UUID.randomUUID())}"
        }
    }

    private suspend fun vaultChecks() {
        val economy = economy(sculk).getOrThrow()
        val alex = UUID.randomUUID()
        val sam = UUID.randomUUID()
        record("vault-with-no-provider-is-unsupported", economy.balance(alex) is SculkFailure.UnsupportedCapability) { "${economy.balance(alex)}" }

        val ledger = TestLedger()
        val services = server.servicesManager
        services.register(LegacyEconomy::class.java, TestLegacyEconomy(ledger), this, ServicePriority.Normal)
        economy.createAccount(alex, "alex").getOrThrow()
        economy.deposit(alex, BigDecimal("10")).getOrThrow()
        economy.transfer(alex, sam, BigDecimal("4")).getOrThrow()
        record(
            "vault-legacy-provider-is-the-fallback",
            economy.api == EconomyApi.VAULT && economy.balance(alex).getOrThrow().compareTo(BigDecimal("6")) == 0 &&
                ledger.balance(sam, "coins").compareTo(BigDecimal("4")) == 0,
        ) { "api ${economy.api}, alex ${ledger.balance(alex, "coins")}, sam ${ledger.balance(sam, "coins")}" }
        record("vault-legacy-refuses-a-second-currency", economy.balance(alex, "gems") is SculkFailure.UnsupportedCapability) {
            "${economy.balance(alex, "gems")}"
        }
        record("vault-blocking-calls-run-on-the-global-thread", ledger.lastCallOnGlobalThread == true) { "last call on global ${ledger.lastCallOnGlobalThread}" }

        services.register(UnlockedEconomy::class.java, TestUnlockedEconomy(ledger), this, ServicePriority.Normal)
        economy.deposit(alex, BigDecimal("2.5"), "gems").getOrThrow()
        economy.transfer(alex, sam, BigDecimal("1"), "gems").getOrThrow()
        record(
            "vault-unlocked-is-preferred-with-currencies",
            economy.api == EconomyApi.VAULT_UNLOCKED && economy.providerName == "SculkTestUnlocked" &&
                economy.balance(alex, "gems").getOrThrow().compareTo(BigDecimal("1.5")) == 0 && economy.currencies().getOrThrow() == listOf("coins", "gems"),
        ) { "api ${economy.api}, provider ${economy.providerName}, gems ${economy.balance(alex, "gems")}, ${economy.currencies()}" }
        val refused = economy.withdraw(sam, BigDecimal("100"))
        record("vault-refusal-carries-the-provider-reason", refused is EconomyFailure && refused.reason == "not enough coins") { "$refused" }
        val legacyOnly = economy(sculk, EconomyApi.VAULT).getOrThrow()
        record("vault-legacy-can-be-chosen-explicitly", legacyOnly.api == EconomyApi.VAULT && legacyOnly.providerName == "SculkTestLegacy") {
            "api ${legacyOnly.api}, provider ${legacyOnly.providerName}"
        }
        services.unregisterAll(this)
    }

    private fun placeholderApiChecks() {
        val bridge = placeholderApi(sculk).getOrThrow()
        val expansion = object : PlaceholderExpansion() {
            override fun getIdentifier() = "itest"

            override fun getAuthor() = "Sculk"

            override fun getVersion() = "1"

            override fun persist() = true

            override fun onRequest(player: OfflinePlayer?, params: String): String? = when (params) {
                "raw" -> "<red>raw"
                "green" -> "§agreen"
                else -> null
            }
        }
        expansion.register()
        val line = text.render("<papi:itest_raw> <papi:itest_green>", bridge.resolver(null))
        val green = line.iterable(ComponentIteratorType.DEPTH_FIRST).any { it.color() == NamedTextColor.GREEN }
        record("placeholderapi-values-are-inserted-never-parsed", plain.serialize(line) == "<red>raw green" && green) { "'${plain.serialize(line)}', green $green" }

        val registry = PlaceholderRegistry(sculk.scope)
        registry.global("sculkit:answer") { 42 }
        val handle = bridge.export(registry, "sculkit").getOrThrow()
        registry.global("sculkit:late") { "late" }
        val answer = PlaceholderAPI.setPlaceholders(null as OfflinePlayer?, "%sculkit_answer% %sculkit_late%")
        record("placeholderapi-serves-exported-sculk-placeholders", answer == "42 late") { answer }
        record("placeholderapi-refuses-a-taken-identifier", bridge.export(registry, "sculkit") is SculkFailure.InvalidInput) { "${bridge.export(registry, "sculkit")}" }
        handle.close()
        record("placeholderapi-closing-unregisters", !PlaceholderAPI.isRegistered("sculkit")) { "still registered" }
        expansion.unregister()
    }

    private fun miniPlaceholdersChecks() {
        val bridge = miniPlaceholders().getOrThrow()
        val registry = PlaceholderRegistry(sculk.scope)
        registry.global("sculkmp:answer") { 42 }
        registry.audience("sculkmp:who") { (audience as? Named)?.name }
        val handle = bridge.export(registry, "sculkmp").getOrThrow()
        val mini = MiniMessage.miniMessage()
        val exported = plain.serialize(mini.deserialize("<sculkmp_answer> <sculkmp_who>", Named("Alex"), MiniPlaceholders.audienceGlobalPlaceholders()))
        record("miniplaceholders-serves-exported-sculk-placeholders", exported == "42 Alex") { exported }

        val expansion = Expansion.builder("itestmp")
            .globalPlaceholder("value") { _, _ -> Tag.selfClosingInserting(Component.text("<b>bold")) }
            .audiencePlaceholder("name") { audience, _, _ -> Tag.selfClosingInserting(Component.text((audience as? Named)?.name ?: "?")) }
            .build()
        expansion.register()
        val imported = plain.serialize(text.render("<itestmp_value> <itestmp_name>", bridge.resolver(Named("Sam"))))
        record("miniplaceholders-expansions-resolve-in-sculk-templates", imported == "<b>bold Sam") { imported }
        expansion.unregister()
        handle.close()
        record("miniplaceholders-closing-unregisters", MiniPlaceholders.expansionByName("sculkmp") == null) { "still registered" }
    }

    private fun floodgateChecks() {
        val players = bedrockPlayers().getOrThrow()
        val nobody = UUID.randomUUID()
        record("floodgate-a-java-or-unknown-player-is-not-bedrock", !players.isBedrock(nobody) && players.bedrock(nobody) == null && players.online.isEmpty()) {
            "isBedrock ${players.isBedrock(nobody)}, online ${players.online}"
        }
        // The prompts' Bedrock forms are internal: reached by name, as the prompts load them, so each form is built
        // through the Cumulus the installed Floodgate carries, then offered to a player who is not there. Floodgate
        // accepts a form for any UUID and drops it unseen, so only a send that throws or links badly fails here.
        val forms = Class.forName("studio.sculk.prompt.floodgate.FloodgateForms").getDeclaredConstructor().newInstance()
        val unanswered: (Any?) -> Unit = {}
        val sent = listOf(
            "text" to Class.forName("studio.sculk.prompt.floodgate.TextForm").constructors.single().newInstance("Title", "Problem", "Label", "typed"),
            "confirm" to Class.forName("studio.sculk.prompt.floodgate.ConfirmForm").constructors.single().newInstance("Title", "Body", "Yes", "No"),
            // The constructor with every parameter: the default for the body adds a second, synthetic one.
            "choose" to Class.forName("studio.sculk.prompt.floodgate.ChoiceForm")
                .getDeclaredConstructor(String::class.java, List::class.java, String::class.java)
                .newInstance("Title", listOf("A", "B"), "Body"),
        ).map { (name, form) ->
            val send = forms.javaClass.methods.single { it.name == name }
            name to send.invoke(forms, nobody, form, unanswered)
        }
        record("floodgate-prompt-forms-build-against-the-installed-cumulus", sent.all { it.second is Boolean }) { "sent $sent" }
    }

    private fun viaVersionChecks() {
        val versions = clientVersions().getOrThrow()
        val ours = server.minecraftVersion
        record("viaversion-reports-the-server-protocol", versions.server.name.contains(ours)) {
            "Via says ${versions.server}, server is $ours"
        }
        record("viaversion-a-player-not-connected-is-refused", versions.protocol(UUID.randomUUID()) is SculkFailure.InvalidInput) {
            "${versions.protocol(UUID.randomUUID())}"
        }
    }

    private fun sparkChecks() {
        when (val metrics = serverMetrics()) {
            // Paper runs its bundled spark by default; Folia's default configuration leaves it disabled.
            is SculkFailure.MissingIntegration -> results["spark-reports-tps-tick-times-and-cpu"] =
                if (server.name == "Folia") "SKIP Folia's default configuration disables its bundled spark" else "FAIL ${metrics.describe()}"
            is SculkFailure -> results["spark-reports-tps-tick-times-and-cpu"] = "FAIL ${metrics.describe()}"
            else -> {
                val spark = metrics.getOrThrow()
                val tps = spark.tps().getOrThrow()
                val ticks = spark.tickDurations().getOrThrow()
                val cpu = spark.processCpu().getOrThrow()
                // Paper runs catch-up ticks after a startup stall (CraftEngine's pack build), so the short window can exceed 20.
                record("spark-reports-tps-tick-times-and-cpu", tps > 0 && tps <= 40 && ticks.max >= 0 && cpu in 0.0..1.0) { "tps $tps, ticks $ticks, cpu $cpu" }
            }
        }
    }

    // FastAsyncWorldEdit runs where Java 21 does; WorldEdit 7.4 needs Java 25 (build.gradle.kts).
    private fun expectedWorldEdit() =
        if (server.pluginManager.getPlugin("FastAsyncWorldEdit") != null) WorldEditEngine.FAST_ASYNC_WORLDEDIT else WorldEditEngine.WORLDEDIT

    private suspend fun check(area: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            logger.log(java.util.logging.Level.SEVERE, "$area checks threw", failure)
            results["$area-ran-to-the-end"] = "FAIL: ${failure::class.simpleName}: ${failure.message}"
            return
        }
        results["$area-ran-to-the-end"] = "PASS"
    }

    // Inline so that a detail may suspend; the same outcome passIf gives.
    private inline fun record(key: String, passed: Boolean, detail: () -> String) {
        results[key] = if (passed) "PASS" else "FAIL: ${detail()}"
    }

    /** An audience with an identity, as a player has, without needing one online. */
    private class Named(val name: String) : Audience {
        private val pointers = Pointers.builder().withStatic(Identity.UUID, UUID.nameUUIDFromBytes(name.toByteArray())).build()

        override fun pointers(): Pointers = pointers
    }
}
