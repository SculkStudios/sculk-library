package studio.sculk.licensing

import studio.sculk.annotation.SculkExperimental
import studio.sculk.diagnostics.DoctorCheck
import studio.sculk.diagnostics.Finding
import studio.sculk.diagnostics.Severity
import java.time.Instant

/** A diagnostic snapshot for [LicenseDoctor]. Reading it performs no network or disk I/O. */
@SculkExperimental
public class LicenseFacts internal constructor(internal val findings: List<Finding>, internal val next: Instant?)

/** Creates the check to register with the plugin's Doctor catalogue. */
@SculkExperimental
public object LicenseDoctor {
    /** Supply [License.facts] from the same product when running this check. */
    public fun check(product: String): DoctorCheck<LicenseFacts> {
        require(validProduct(product))
        return object : DoctorCheck<LicenseFacts> {
            override val id = "$product:license"
            override val name = "license"
            override val summary = "Checks when this plugin last renewed its licence."
            override val docsUrl = "https://docs.sculk.studio/guides/license-checks/"

            override fun run(facts: LicenseFacts): List<Finding> = facts.findings.filter { it.checkId == id }
        }
    }
}

private val sensitiveText = Regex("(?i)SLK-|[A-Za-z0-9_-]{60,}")

private val formatting = Regex("""(?:\x1b\[|\x9b)[0-?]*[ -/]*[@-~]|§.?|<[^<>]*>|[<>]""")
private val controls = Regex("""[\p{Cc}\p{Cf}\p{Zl}\p{Zp}\s]+""")
private val privateLocation = Regex("""[/\\@]|[\p{L}\p{N}]\.[\p{L}\p{N}]|::|(?:[a-fA-F0-9]+:){2}""")

internal fun String.ownerText(key: ResolvedKey): String? {
    val clean = replace(formatting, "").replace(controls, " ").trim().take(200).dropLastWhile(Char::isHighSurrogate)
    return clean.takeUnless {
        it.isBlank() || it.contains(key.key.normalised.reveal(), ignoreCase = true) || sensitiveText.containsMatchIn(it)
    }
}

internal class LeaseInfo(answer: Opened.Verified, val received: Long, key: ResolvedKey) {
    private val lease = answer.payload as Payload.Lease
    val kid = answer.claims.kid.takeUnless { it.contains(key.key.normalised.reveal(), ignoreCase = true) } ?: "hidden"
    val expiry = answer.certificateExpiry
    val until = received + (lease.notAfter - answer.claims.iat)
    val due = received + (lease.renewAfter - answer.claims.iat)
    val notices = lease.notices.map { notice ->
        notice.ownerText(key) ?: "A licence notice is available. Contact support for details."
    }

    fun restartAdvice(now: Long): String {
        val hours = (until - now).coerceAtLeast(0) / 3600
        if (now > until) return "Reconnect before restarting this server."
        val time = when (hours) {
            0L -> "less than an hour"
            1L -> "1 hour"
            else -> "$hours hours"
        }
        return "This server can still start without a connection for $time."
    }
}

internal data class Diagnostics(
    val key: ResolvedKey,
    val lease: LeaseInfo? = null,
    val offline: Boolean = false,
    val refusal: LicenseFailure? = null,
    val unsaved: Boolean = false,
    val skew: LicenseCode? = null,
    val next: Instant? = null,
) {
    fun facts(product: String, install: String, now: Long, downloadRefusal: String?, notices: List<String>): LicenseFacts {
        val findings = mutableListOf<Finding>()
        fun report(kind: String, severity: Severity, message: String, fix: String = "") {
            findings += Finding("$product:license", severity, message, fix, kind = kind)
        }
        val summary = "Key ${key.key.fingerprint} from ${key.origin.label}. Install ${install.take(8)}. Next check ${next ?: "none"}."
        report("source", Severity.INFO, summary)
        if (downloadRefusal != null) {
            report("download-refused", Severity.INFO, "[$downloadRefusal] The key in this download was refused.")
        }
        for (notice in notices) {
            val safe = if (privateLocation.containsMatchIn(notice)) "See the licence notice in the server console." else notice
            report("notice", Severity.INFO, safe)
        }
        if (unsaved) {
            report(
                "unsaved",
                Severity.WARNING,
                "The last renewal could not be saved completely.",
                "Check file access in the plugin folder.",
            )
        }
        if (refusal != null) {
            report("refused", Severity.ERROR, LicenseMessages.message(refusal.code, refusal.lk), "Check the server console for details.")
        } else if (lease == null && !unsaved) {
            report("checks-ended", Severity.WARNING, "This release can start without a reply.", "Check for a newer release.")
        } else if (lease != null) {
            val details = "Last success ${Instant.ofEpochSecond(lease.received)}. " +
                "Key ${lease.kid} expires ${Instant.ofEpochSecond(lease.expiry)}."
            when {
                now > lease.until -> report("lapsed", Severity.ERROR, "Saved licence expired. $details", LicenseCode.LK_06.advice)

                offline -> report(
                    "offline",
                    Severity.WARNING,
                    "${lease.restartAdvice(now)} $details",
                    LicenseCode.LK_20.advice,
                )

                else -> report("validated", Severity.INFO, "Licence validated. $details")
            }
            if (now > lease.due) report("overdue", Severity.WARNING, "Licence renewal is overdue.", LicenseCode.LK_20.advice)
        }
        if (skew != null) report("clock", Severity.WARNING, LicenseMessages.message(skew), skew.advice)
        return LicenseFacts(findings, next)
    }
}
