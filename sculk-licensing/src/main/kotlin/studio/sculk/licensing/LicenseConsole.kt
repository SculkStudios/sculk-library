package studio.sculk.licensing

import studio.sculk.SculkFailure
import studio.sculk.runtime.SculkLog
import studio.sculk.time.SculkClock
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.http.HttpTimeoutException
import java.nio.channels.UnresolvedAddressException
import java.security.cert.CertificateException
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLException

internal enum class ConnectionIssue(val advice: String) {
    DNS("The host name was not found. Ask your host to check DNS for this address."),
    REFUSED("The connection was refused."),
    TIMEOUT("There was no answer in time."),
    TLS("The secure connection was cut off."),
    CERTIFICATE("Java does not trust the certificate. Ask your host to check the proxy and Java updates."),
    UNEXPECTED("An unexpected reply arrived. Ask your host to check the proxy."),
    ;

    fun explain(host: String): String = when (this) {
        REFUSED, TIMEOUT, TLS -> "$advice Ask your host to allow outbound HTTPS (port 443) to $host."
        else -> advice
    }

    companion object {
        fun of(failure: Throwable): ConnectionIssue? {
            val causes = generateSequence(failure) { it.cause }.take(12).toList()
            return when {
                causes.any { it is UnknownHostException || it is UnresolvedAddressException } -> DNS
                causes.any { it is CertificateException } -> CERTIFICATE
                causes.any { it is HttpTimeoutException || it is SocketTimeoutException || it is TimeoutException } -> TIMEOUT
                causes.any { it is SSLException } -> TLS
                causes.any { it is ConnectException } -> REFUSED
                else -> null
            }
        }
    }
}

internal class ContactFailure(val code: LicenseCode, val issue: ConnectionIssue?)

internal class LicenseConsole(
    private val product: LicenseProduct,
    version: String,
    private val log: SculkLog,
    private val clock: SculkClock,
) {
    private val version = version.take(32).replace(Regex("[^a-zA-Z0-9_.+-]"), "_")

    fun line(text: String, warn: Boolean = false, error: Boolean = false) {
        try {
            val message = "[${product.displayName}] $text"
            when {
                error -> log.error(message)
                warn -> log.warn(message)
                else -> log.info(message)
            }
        } catch (_: Throwable) {
            // The host logger can be unavailable during a reload.
        }
    }

    fun failed(
        failure: SculkFailure,
        key: ResolvedKey? = null,
        install: String? = null,
        request: String? = null,
        sources: KeySource? = null,
        download: String? = null,
        cause: String = "local",
    ): SculkFailure {
        val license = (failure as? LicenseFailure)?.withHelp(product)
        val missing = listOf(LicenseCode.LK_01, LicenseCode.LK_02, LicenseCode.LK_03)
        val yaml = sources?.readers?.firstNotNullOfOrNull { it.config }
        if (yaml != null && license != null && (license.code in missing || license.showYaml)) {
            val path = yaml.toAbsolutePath().normalize()
            val action = if (java.nio.file.Files.notExists(path)) "Create" else "Edit"
            val reason = if (license.showYaml) "Put license and key on two lines." else "No licence key found."
            val step = "$action $path as shown. Replace YOUR-KEY with your licence key, then restart the server."
            line("[${license.lk}] $reason $step${product.help(license.lk)}", error = true)
            line("license:", error = true)
            line("  key: YOUR-KEY", error = true)
        } else {
            val text = when {
                license == null -> failure.describe()
                sources != null -> license.describe()
                license.hint != null -> license.message + product.help(license.lk)
                else -> license.message
            }
            line(text, error = true)
        }
        support(license?.lk ?: "BROKEN", key, install, request, download, cause)
        return license ?: failure
    }

    fun support(code: String, key: ResolvedKey?, install: String?, request: String?, download: String?, cause: String) {
        val source = when (val origin = key?.origin) {
            LicenseSource.EMBEDDED -> "jar"
            LicenseSource.YAML -> "config"
            null -> "-"
            else -> origin.name.lowercase()
        }
        val id = request?.takeIf {
            it.matches(requestPattern) && key?.key?.normalised?.reveal()?.equals(it, ignoreCase = true) != true
        }
        val plugin = "${product.id} $version"
        val ref = key?.key?.fingerprint ?: "-"
        val short = install?.take(8) ?: "-"
        val other = download?.let { " | download $it" }.orEmpty()
        line(
            "Support | $code | $plugin | key $ref | $source | install $short | request ${id ?: "-"} | ${clock.now()}$other | cause $cause",
            error = true,
        )
    }

    fun contacts(issues: Map<String, ContactFailure>, detail: String = "") {
        issues.entries.forEachIndexed { index, (host, problem) ->
            val code = problem.code
            val advice = problem.issue?.explain(host) ?: code.advice
            val extra = if (index == issues.size - 1 && detail.isNotEmpty()) " $detail" else ""
            line("[${code.lk}] $host: $advice$extra${product.help(code.lk)}", warn = true)
        }
    }

    private companion object {
        val requestPattern = Regex("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
