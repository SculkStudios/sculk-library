package studio.sculk.tooling.metrics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.tooling.PluginFlavour
import studio.sculk.tooling.doctor.Relocation

class BStatsTest {
    @Test
    fun `Paper and Bukkit-style plugins get bstats-bukkit and Velocity plugins bstats-velocity`() {
        assertEquals("org.bstats:bstats-bukkit:${BStats.VERSION}", BStats.coordinates(PluginFlavour.PAPER))
        assertEquals("org.bstats:bstats-bukkit:3.1.0", BStats.coordinates(PluginFlavour.BUKKIT, "3.1.0"))
        assertEquals("org.bstats:bstats-velocity:${BStats.VERSION}", BStats.coordinates(PluginFlavour.VELOCITY))
    }

    @Test
    fun `bStats is relocated beside the plugin's other shaded libraries, never without a prefix`() {
        assertEquals(Relocation("org.bstats", "com.example.hud.libs.bstats"), BStats.relocation("com.example.hud.libs"))
        assertThrows<IllegalArgumentException> { BStats.relocation("") }
    }

    @Test
    fun `bStats' licence is its MIT notice with the copyright line`() {
        val licence = BStats.licence()
        assertTrue(licence.contains("Copyright (c) 2021 Bastian Oppermann"), licence)
        assertTrue(licence.contains("Permission is hereby granted, free of charge"), licence)
    }

    @Test
    fun `the generated class sits beside the main class`() {
        assertEquals("com.example.hud.SculkMetrics", BStats.defaultMetricsClass("com.example.hud.HudPlugin"))
        assertEquals("SculkMetrics", BStats.defaultMetricsClass("HudPlugin"))
    }

    @Test
    fun `a service id, class name or version that cannot be generated is refused with the reason`() {
        assertTrue(BStats.problems(12345, "com.example.SculkMetrics", "3.2.1").isEmpty())
        val problems = BStats.problems(0, "com.example.not a class", "3.2.1\nx")
        assertEquals(3, problems.size, problems.toString())
        assertThrows<IllegalArgumentException> { BStats.source(PluginFlavour.PAPER, "com.example.SculkMetrics", -1) }
    }

    @Test
    fun `the Paper class starts bstats-bukkit for the plugin with the service id`() {
        val source = BStats.source(PluginFlavour.PAPER, "com.example.hud.SculkMetrics", 12345)
        assertTrue(source.startsWith("package com.example.hud;\n\nimport org.bstats.bukkit.Metrics;\n"), source)
        assertTrue(source.contains("public final class SculkMetrics {"), source)
        assertTrue(source.contains("public static final int SERVICE_ID = 12345;"), source)
        assertTrue(source.contains("public static Metrics start(org.bukkit.plugin.Plugin plugin) {"), source)
        assertTrue(source.contains("        return new Metrics(plugin, SERVICE_ID);"), source)
        assertTrue(source.endsWith("}\n"), source)
    }

    @Test
    fun `the Velocity class starts bStats through the injected factory, and a default-package class has no package line`() {
        val source = BStats.source(PluginFlavour.VELOCITY, "Metrics2", 7)
        assertFalse(source.contains("package "), source)
        assertTrue(source.startsWith("import org.bstats.velocity.Metrics;"), source)
        assertTrue(source.contains("public static Metrics start(Metrics.Factory factory, Object plugin) {"), source)
        assertTrue(source.contains("return factory.make(plugin, SERVICE_ID);"), source)
    }
}
