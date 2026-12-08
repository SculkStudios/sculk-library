// The annotation processor that writes sculk-maven-plugin's META-INF/maven/plugin.xml from its Mojo
// annotations and Javadoc (ADR-0050). Runs inside javac; never published.
plugins {
    id("sculk.jvm")
    id("org.jlleitschuh.gradle.ktlint")
}

ktlint {
    version = libs.versions.ktlint.asProvider().get()
}

dependencies {
    // The processor reads the annotations by name; the tests compile Mojos that use the real ones.
    testImplementation(libs.maven.plugin.annotations)
}
