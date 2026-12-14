package studio.sculk.doctor

import studio.sculk.annotation.SculkExperimental
import studio.sculk.diagnostics.DoctorCatalogue
import studio.sculk.diagnostics.DoctorCheck
import studio.sculk.diagnostics.Finding

/**
 * A check of a plugin's own over facts of type [F], for [Doctor.register]. [id] is namespaced,
 * `myplugin:receiver-port`, and [run] returns the findings, each under [id]; empty when the check
 * passes. [docsUrl] is the plugin's page for the check, or empty for none.
 */
@SculkExperimental
public fun <F> doctorCheck(
    id: String,
    name: String,
    summary: String,
    docsUrl: String = "",
    run: (facts: F) -> List<Finding>,
): DoctorCheck<F> {
    PluginCheckIds.requireValid(id)
    val body = run
    return object : DoctorCheck<F> {
        override val id = id
        override val name = name
        override val summary = summary
        override val docsUrl = docsUrl

        override fun run(facts: F): List<Finding> = body(facts)

        override fun toString(): String = "DoctorCheck($id)"
    }
}

/** The rule for the ids of checks a plugin registers, which keeps them apart from Sculk's `SDxxx` catalogue. */
internal object PluginCheckIds {
    private val ID = Regex("([a-z0-9][a-z0-9_.-]*):[a-z0-9][a-z0-9_.-]*")

    fun isPluginId(id: String): Boolean = ID.matchEntire(id)?.groupValues?.get(1)?.let { it != RESERVED } ?: false

    fun requireValid(id: String) {
        require(isPluginId(id)) {
            "A plugin's Doctor check id is namespace:name in lower-case letters, digits, '_', '.' or '-', with a namespace " +
                "other than '$RESERVED', such as 'myplugin:receiver-port'; found '$id'."
        }
    }

    /** The docs link of [check], or null for a plugin's check that names no page of its own. */
    fun docsOf(check: DoctorCheck<*>): String? = when {
        !isPluginId(check.id) -> check.docsUrl
        check.docsUrl.isBlank() || check.docsUrl == DoctorCatalogue.docsUrl(check.id) -> null
        else -> check.docsUrl
    }

    private const val RESERVED = "sculk"
}
