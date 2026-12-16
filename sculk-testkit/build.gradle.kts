plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio test kit: a deterministic executor, runtime, clock and command sender, and fake packets, for testing plugin logic " +
    "without a server."

dependencies {
    api(project(":sculk-platform-api"))
    api(project(":sculk-commands"))
    api(project(":sculk-permissions"))
    api(libs.coroutines.test)
    // Tests have no server to provide Adventure, so the test kit brings it.
    api(libs.adventure.api)
    api(libs.adventure.minimessage)
    api(libs.adventure.plain)
    // FakePackets is for plugins that already depend on the packets API; the kit never brings it to the others.
    compileOnly(project(":sculk-packets-api"))
    testImplementation(project(":sculk-packets-api"))
    // Licence fakes are available to plugins that bring the licence client.
    compileOnly(project(":sculk-licensing"))
    compileOnly(libs.serialization.json)
    testImplementation(project(":sculk-licensing"))
    testImplementation(libs.serialization.json)
    // FakeWebEngine likewise reaches only plugins that already depend on sculk-web.
    compileOnly(project(":sculk-web"))
    testImplementation(project(":sculk-web"))
    // FakeDiscord likewise reaches only plugins that already depend on sculk-discord.
    compileOnly(project(":sculk-discord"))
    testImplementation(project(":sculk-discord"))
    // The connection fakes likewise reach only plugins that already depend on sculk-connection.
    compileOnly(project(":sculk-connection"))
    testImplementation(project(":sculk-connection"))
    // FakeNetwork likewise reaches only plugins that already depend on sculk-network.
    compileOnly(project(":sculk-network"))
    testImplementation(project(":sculk-network"))
}
