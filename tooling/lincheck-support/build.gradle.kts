// What every Lincheck suite shares (the sculk.lincheck convention adds it to each lincheckTest source set). Never published.
plugins {
    id("sculk.jvm")
    id("org.jlleitschuh.gradle.ktlint")
}

ktlint {
    version = libs.versions.ktlint.asProvider().get()
}

dependencies {
    api(libs.lincheck)
}
