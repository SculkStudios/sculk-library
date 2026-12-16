package studio.sculk.licensing

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.getOrThrow
import java.net.UnknownHostException
import java.nio.file.Path
import javax.net.ssl.SSLHandshakeException
import kotlin.io.path.writeText

internal class LicenseConsoleExamplesTest {
    @Test
    fun `sample startup transcripts contain only shareable references`(@TempDir folder: Path) {
        val samples = mutableListOf<String>()
        fun sample(title: String, scenario: suspend ClientFixture.() -> Unit) {
            client(folder.resolve(samples.size.toString())) {
                scenario()
                check(log.isNotEmpty() && log.none { fixtureKey() in it || fixtureKey(1) in it })
                samples += "$title\n" + log.joinToString("\n")
            }
        }

        fun ClientFixture.record(index: Int) = withRequestId("019bb123-abcd-7123-8123-00000000000$index")
        sample("1. Missing key and file") {
            start(KeySources.yaml(Path.of("plugins/Example/config.yml"))).expect(LicenseCode.LK_03)
        }
        sample("2. Configured key accepted") {
            rejectFirst("key_unknown")
            java.nio.file.Files.createDirectories(this.folder)
            start(configKeys(), via = record(2)).getOrThrow()
        }
        sample("3. Revoked key") {
            server.refuse("key_revoked", "LK-12", message = "This licence has been revoked. Contact support with this line.")
            start(via = record(3)).expect(LicenseCode.LK_12)
        }
        sample("4. Network limit") {
            val text = "This licence is in use on its maximum number of networks. " +
                "Free one in your licence portal (https://portal.invalid), or open a ticket if you need more."
            server.refuse("activation_limit", "LK-16", 409, text)
            start(via = record(4)).expect(LicenseCode.LK_16)
        }
        sample("5. Name not found") {
            start(via = LicenseProvider { throw UnknownHostException() }).expect(LicenseCode.LK_05)
        }
        sample("6. Untrusted certificate") {
            start(via = LicenseProvider { throw SSLHandshakeException("untrusted") }).expect(LicenseCode.LK_05)
        }
        sample("7. New refusal code") {
            server.refuse("future", "LK-88", message = "Confirm the move in your account, then restart the server.")
            check((start(via = record(7)) as LicenseFailure).lk == "LK-88")
        }
        sample("8. First start with a notice") {
            server.accept(notices = listOf("Your move is open until 5 January. You can start the new server now."))
            open()
        }
        if (Runtime.version().feature() == 21) {
            Path.of("../build/k2-messages.txt").writeText(samples.joinToString("\n\n", postfix = "\n"))
        }
    }
}
