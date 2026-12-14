package studio.sculk.tooling.obfuscate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ObfuscationMappingTest {
    private val mapping = ObfuscationMapping.parse(
        """
        # compiler: ProGuard
        com.example.shop.ConfigProbe -> com.example.shop.ConfigProbe:
        # {"fileName":"ConfigProbe.kt","id":"sourceFile"}
            com.example.shop.ConfigProbe INSTANCE -> INSTANCE
            10:12:void run():20:22 -> run
        com.example.shop.Lookup -> com.example.shop.a:
        # {"fileName":"Lookup.kt","id":"sourceFile"}
            java.lang.String name -> a
            1:3:java.lang.Class find(java.lang.String):7:9 -> a
            4:4:void other():30 -> a
            void <init>() -> <init>
        """.trimIndent(),
    )

    @Test
    fun `frames of renamed classes get their original class, method, file and line back`() {
        val trace = listOf(
            "java.lang.ClassNotFoundException: com.example.shop.Reflected",
            "\tat java.base/java.lang.Class.forName(Class.java:421)",
            "\tat com.example.shop.a.a(SourceFile:2)",
            "\tat com.example.shop.a.a(SourceFile:4)",
            "\tat com.example.shop.ConfigProbe.run(SourceFile:11)",
        ).joinToString("\n")
        val lines = mapping.deobfuscate(trace).lines()
        assertEquals("java.lang.ClassNotFoundException: com.example.shop.Reflected", lines[0])
        assertEquals("\tat java.base/java.lang.Class.forName(Class.java:421)", lines[1])
        assertEquals("\tat com.example.shop.Lookup.find(Lookup.kt:8)", lines[2])
        assertEquals("\tat com.example.shop.Lookup.other(Lookup.kt:30)", lines[3])
        assertEquals("\tat com.example.shop.ConfigProbe.run(ConfigProbe.kt:21)", lines[4])
    }

    @Test
    fun `renamed class names in messages are restored`() {
        assertEquals(
            "java.lang.ClassCastException: com.example.shop.Lookup cannot be cast to java.lang.String",
            mapping.deobfuscate("java.lang.ClassCastException: com.example.shop.a cannot be cast to java.lang.String"),
        )
    }
}
