import com.github.jk1.license.filter.LicenseBundleNormalizer
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinJvm
import com.vanniktech.maven.publish.SourcesJar

// A published Kotlin code module: sources, Dokka javadoc and the licence gate. Libraries apply it through
// sculk.publish; build tooling such as sculk-tooling-core applies it alone and stays out of the BOM.
plugins {
    id("sculk.publish-base")
    id("org.jetbrains.dokka")
    id("com.github.jk1.dependency-license-report")
}

// What a published artifact puts on a consumer's runtime classpath must carry an allowed licence;
// compileOnly platform APIs never reach consumers through Sculk and are not checked here.
licenseReport {
    configurations = arrayOf("runtimeClasspath")
    allowedLicensesFile = rootProject.file("gradle/allowed-licenses.json")
    filters = arrayOf(LicenseBundleNormalizer())
}

// Nothing publishes without the gate. It stays out of `check` because gradle-license-report 3.1.6 (the latest)
// keeps the Project in its tasks, so any build that schedules them loses the configuration cache. CI runs
// `./gradlew checkLicense`, which selects it in every published module.
tasks.withType<AbstractPublishToMaven>().configureEach {
    dependsOn("checkLicense")
}

tasks.named { it in setOf("checkLicensePreparation", "generateLicenseReport", "checkLicense") }.configureEach {
    notCompatibleWithConfigurationCache("gradle-license-report 3.1.6 reads the Project at execution time")
}

// Dokka reads a module's summary from a Markdown file whose first heading names the module, so the
// Gradle description is written into one rather than kept twice.
val dokkaModulePage = tasks.register("writeDokkaModulePage") {
    val page = layout.buildDirectory.file("dokka-includes/module.md")
    val module = project.name
    val summary = provider { project.description.orEmpty() }
    inputs.property("summary", summary)
    outputs.file(page)
    doLast { page.get().asFile.writeText("# Module $module\n\n${summary.get()}\n") }
}

dokka {
    moduleName = project.name
    dokkaSourceSets.configureEach {
        includes.from(dokkaModulePage)
        sourceLink {
            localDirectory = layout.projectDirectory.dir("src/main/kotlin")
            remoteUrl("https://github.com/SculkStudios/sculk-library/tree/dev/${project.name}/src/main/kotlin")
            remoteLineSuffix = "#L"
        }
    }
    pluginsConfiguration.html {
        customStyleSheets.from(isolated.rootProject.projectDirectory.file("docs/dokka/sculk.css"))
        homepageLink = "https://docs.sculk.studio/"
        footerMessage = "Sculk Studio is MIT licensed. Not an official Minecraft product."
    }
}

mavenPublishing {
    configure(KotlinJvm(javadocJar = JavadocJar.Dokka("dokkaGeneratePublicationHtml"), sourcesJar = SourcesJar.Sources()))
}
