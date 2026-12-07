plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio economy through VaultUnlocked, with legacy Vault as the fallback: UUID accounts, BigDecimal amounts and " +
    "currencies, Folia-aware and never blocking a tick for providers that load asynchronously (ADR-0040)."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-paper"))
    compileOnly(libs.paper.api.floor)
    // LGPL-3.0 or later; carries VaultUnlocked (net.milkbowl.vault2) and legacy Vault (net.milkbowl.vault).
    // The Vault plugin provides both at runtime; never shaded.
    compileOnly(libs.vaultunlocked.api)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
