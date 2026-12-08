package studio.sculk.gradle

import java.util.Properties

/**
 * Values the Sculk build writes into this jar: the Sculk version it was released with and the server builds
 * `gradle/servers.json` pins, so a plugin's run tasks start the builds Sculk itself is tested on.
 */
internal object Defaults {
    private val values: Properties = Properties().apply {
        val stream = Defaults::class.java.getResourceAsStream("/studio/sculk/gradle/defaults.properties")
            ?: error("defaults.properties is missing from the Sculk Gradle plugin.")
        stream.use(::load)
    }

    private fun string(key: String): String = values.getProperty(key) ?: error("defaults.properties has no '$key'.")

    val sculkVersion: String get() = string("sculk.version")
    val paperVersion: String get() = string("paper.version")
    val paperBuild: Int get() = string("paper.build").toInt()
    val foliaVersion: String get() = string("folia.version")
    val foliaBuild: Int get() = string("folia.build").toInt()
    val velocityVersion: String get() = string("velocity.version")
    val velocityBuild: Int get() = string("velocity.build").toInt()
}
