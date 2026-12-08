package studio.sculk.gradle

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.Directory
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.TaskProvider
import org.gradle.internal.os.OperatingSystem
import java.net.URI
import java.security.MessageDigest

/**
 * The Maven releases the consumer and Maven plugin tests run, each pinned by the SHA-512 Apache publishes
 * beside it, like every server jar the build downloads.
 */
object MavenDistributions {
    val PINNED: Map<String, String> = linkedMapOf(
        "3.9.16" to "ed41650d42485cfc243fad22158caf9cbb5dc408ce7a09ddb94dd42a019de929ca43065bfa450612cf12bf78b5cafa3884b96c090de326ff590448c933454af3",
        "3.10.2" to "a24007fbf26eb885de8ba07c54fa05bb12e97082d16bfcd37283708b9db60232768435a0165ef0ed7c1309af843c11bf797f9959b9ca0a7343b055a165d8761c",
        "4.0.0-rc-7" to "7eda14fa057d673a8866affeecb4296d2f50c2acb91b6a46e8ac993446ebe4d7236d70f418bd4eb5f344dc86ef403bb6d2bb3f02ca4da9261ba3657fd3a12753",
    )
}

/** An unpacked, checksum-verified Maven: the task that unpacks it and its `mvn` launcher. */
class MavenDistribution(val unpack: TaskProvider<Sync>, val launcher: Provider<String>)

/**
 * Registers `downloadMaven<version>` and `unpackMaven<version>` for a version in [MavenDistributions.PINNED],
 * downloading into this project's build directory and failing on a checksum mismatch.
 */
fun Project.mavenDistribution(version: String): MavenDistribution {
    val sha512 = MavenDistributions.PINNED[version] ?: throw GradleException("Maven $version is not pinned in MavenDistributions.")
    val suffix = version.replace(Regex("[^A-Za-z0-9]"), "_")
    val zip = layout.buildDirectory.file("maven/apache-maven-$version-bin.zip")
    val download = tasks.register("downloadMaven$suffix") {
        val url = "https://repo1.maven.org/maven2/org/apache/maven/apache-maven/$version/apache-maven-$version-bin.zip"
        inputs.property("url", url)
        inputs.property("sha512", sha512)
        outputs.file(zip)
        doLast {
            val file = zip.get().asFile.apply { parentFile.mkdirs() }
            URI(url).toURL().openStream().use { input -> file.outputStream().use(input::copyTo) }
            val actual = MessageDigest.getInstance("SHA-512").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
            if (actual != sha512) {
                file.delete()
                throw GradleException("Maven $version has SHA-512 $actual, expected $sha512.")
            }
        }
    }
    val destination: Provider<Directory> = layout.buildDirectory.dir("maven/$version")
    val unpack = tasks.register("unpackMaven$suffix", Sync::class.java) {
        dependsOn(download)
        from(zipTree(zip))
        into(destination)
    }
    val script = if (OperatingSystem.current().isWindows) "mvn.cmd" else "mvn"
    return MavenDistribution(unpack, destination.map { it.file("apache-maven-$version/bin/$script").asFile.absolutePath })
}
