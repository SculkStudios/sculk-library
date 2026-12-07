// Versions come from the BOM alone.
dependencies {
    "implementation"(platform("studio.sculk:sculk-bom:${providers.gradleProperty("sculk.version").get()}"))
    "implementation"("studio.sculk:sculk-text")
    "implementation"("studio.sculk:sculk-config")
}
