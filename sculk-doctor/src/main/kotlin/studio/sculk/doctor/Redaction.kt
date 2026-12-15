package studio.sculk.doctor

import studio.sculk.Secret
import studio.sculk.diagnostics.Finding
import studio.sculk.failure.FailureSettings

/**
 * Masks what looks like a credential in text the Doctor shows or writes: webhook URLs, a user and
 * password in a URL, bearer tokens and `token=`-style pairs, by [FailureSettings.DEFAULT_REDACTIONS].
 */
internal object Redaction {
    // Security boundary: server log lines and plugin findings may quote a secret; doctor.json is pasted into support tickets.
    fun redact(text: String): String = FailureSettings.DEFAULT_REDACTIONS.fold(text) { result, pattern ->
        pattern.replace(result) { match ->
            // A key=value pair keeps its key, so the line still says which setting was involved.
            if (match.groups.size > 3 && match.groups[2] != null) {
                "${match.groupValues[1]}${match.groupValues[2]}${Secret.REDACTED}"
            } else {
                Secret.REDACTED
            }
        }
    }

    fun redact(finding: Finding): Finding =
        finding.copy(message = redact(finding.message), fix = redact(finding.fix), subject = finding.subject?.let { redact(it) })
}
