import org.jetbrains.dokka.gradle.tasks.DokkaGenerateTask
import studio.sculk.gradle.StripDokkaIdentityHashes

// Dokka as every Sculk build runs it, so the javadoc jars and the API reference rebuild byte for byte on any machine.
plugins {
    id("org.jetbrains.dokka")
}

// Dokka lowercases page file names with the default locale, so a Turkish locale writes `table-ındexes.html`.
dokka {
    dokkaGeneratorIsolation = ProcessIsolation {
        systemProperties.putAll(mapOf("user.language" to "en", "user.country" to "US"))
    }
}

tasks.withType<DokkaGenerateTask>().configureEach {
    doLast(StripDokkaIdentityHashes)
}
