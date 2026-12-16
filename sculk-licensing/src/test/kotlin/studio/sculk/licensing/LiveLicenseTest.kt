package studio.sculk.licensing

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import org.junit.jupiter.api.io.TempDir
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeRuntime
import studio.sculk.testkit.assertClean
import java.nio.file.Path
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

/** Run directly in a test JVM with a disposable installation and the service's test root. */
@EnabledIfSystemProperty(named = "sculk.license.live", matches = "true")
internal class LiveLicenseTest {
    @Test
    fun `activate renew start offline and release`(@TempDir folder: Path) {
        fun required(name: String) = requireNotNull(System.getProperty("sculk.license.$name")) { "Missing test property $name." }
        val root = required("rootId")
        val product = LicenseProduct(
            required("product"),
            "Example",
            mapOf(root to required("root")),
            emptySet(),
            listOf(required("endpoint")),
            Instant.MAX,
            "test",
        )
        val keys = KeySources.systemProperty("sculk.license.key")
        val runtime = FakeRuntime().also { it.start() }
        try {
            runtime.executor.run(maxWait = 65.seconds) {
                suspend fun open(provider: LicenseProvider) = Licensing.open(
                    runtime.scope,
                    product,
                    keys,
                    folder,
                    required("version"),
                    runtime.logged,
                    provider,
                ).getOrThrow()
                val online = open(SculkLicensingProvider())
                try {
                    online.recheck().getOrThrow()
                    assertTrue(online.facts().findings.any { it.kind == "validated" })
                } finally {
                    online.close()
                }
                var connected = false
                val remote = SculkLicensingProvider()
                val offline = open(LicenseProvider { if (connected) remote.validate(it) else LicenseResponse(null) })
                try {
                    assertTrue(offline.facts().findings.any { it.kind == "offline" })
                    connected = true
                    offline.deactivate().getOrThrow()
                } finally {
                    offline.close()
                }
            }
        } finally {
            runtime.assertClean()
        }
    }
}
