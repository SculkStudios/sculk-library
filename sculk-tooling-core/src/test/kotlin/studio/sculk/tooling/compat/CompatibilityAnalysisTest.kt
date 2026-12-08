package studio.sculk.tooling.compat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.tooling.doctor.Severity

class CompatibilityAnalysisTest {
    private val index = PaperApiIndex.parse(
        """
        # test
        anchors	1.21.4	1.21.11	26.1.2	26.2	26.3
        C	org/bukkit/NewThing	01111	00000
        C	org/bukkit/Gone	11100	00000
        M	org/bukkit/entity/HumanEntity	newMethod	()V	01111	00000
        M	org/bukkit/entity/HumanEntity	preview	()V	11111	00011
        F	org/bukkit/Bukkit	LATER	-	00011	00000
        """.trimIndent(),
    )

    private val api = mapOf(
        "org/bukkit/entity/Player" to
            ApiClass("org/bukkit/entity/Player", listOf("org/bukkit/entity/HumanEntity"), setOf("getName()Ljava/lang/String;"), emptySet()),
        "org/bukkit/entity/HumanEntity" to
            ApiClass("org/bukkit/entity/HumanEntity", listOf("java/lang/Object"), setOf("newMethod()V", "preview()V"), emptySet()),
        "org/bukkit/Bukkit" to ApiClass("org/bukkit/Bukkit", emptyList(), emptySet(), setOf("LATER")),
        "org/bukkit/NewThing" to ApiClass("org/bukkit/NewThing", emptyList(), emptySet(), emptySet()),
    )

    private fun analyse(apiVersion: String, vararg references: ApiReference, ignored: List<String> = emptyList()) =
        CompatibilityAnalysis.analyse(references.associateWith { setOf("com.example.Main") }, api::get, index, apiVersion, ignored)

    private val inherited = ApiReference(ReferenceKind.METHOD, "org/bukkit/entity/Player", "newMethod", "()V")

    @Test
    fun `a method inherited from a supertype that is newer than the api-version is too new`() {
        val report = analyse("1.21.4", inherited)
        val entry = report.entries.single()
        assertEquals(Risk.TOO_NEW, entry.risk)
        assertEquals("1.21.11", entry.requiredAnchor)
        assertEquals("1.21.11", report.requiredAnchor)
        assertEquals(AnchorStatus.MISSING, entry.statuses[0])
        assertEquals(AnchorStatus.PRESENT, entry.statuses[1])
        assertTrue(report.toText().contains("org.bukkit.entity.Player#newMethod()V"), report.toText())
        assertTrue(report.toJson().contains("\"requiredApiVersion\": \"1.21.11\""), report.toJson())
    }

    @Test
    fun `the same use is fine when the api-version is the anchor that added it`() {
        assertTrue(analyse("1.21.11", inherited).entries.isEmpty())
    }

    @Test
    fun `an api-version between anchors leaves an unchecked addition as a warning, not an error`() {
        val entry = analyse("1.21.6", inherited).entries.single()
        assertEquals(Risk.UNVERIFIED, entry.risk)
        assertNull(entry.requiredAnchor)
    }

    @Test
    fun `classes removed on the newest anchor and experimental members are reported as risks`() {
        val report = analyse(
            "1.21.11",
            ApiReference(ReferenceKind.CLASS, "org/bukkit/Gone"),
            ApiReference(ReferenceKind.METHOD, "org/bukkit/entity/Player", "preview", "()V"),
            ApiReference(ReferenceKind.METHOD, "org/bukkit/entity/Player", "getName", "()Ljava/lang/String;"),
        )
        assertEquals(listOf(Risk.REMOVED, Risk.EXPERIMENTAL), report.entries.map { it.risk })
        assertEquals(3, report.referencesChecked)
    }

    @Test
    fun `fields, classes and ignore rules are honoured`() {
        val field = ApiReference(ReferenceKind.FIELD, "org/bukkit/Bukkit", "LATER")
        val type = ApiReference(ReferenceKind.CLASS, "org/bukkit/NewThing")
        assertEquals("26.2", analyse("1.21.4", field, type).requiredAnchor)
        assertTrue(analyse("1.21.4", field, type, ignored = listOf("org.bukkit.Bukkit#LATER", "org.bukkit.")).entries.isEmpty())
        assertEquals(1, analyse("1.21.4", field, type, ignored = listOf("org.bukkit.NewThing")).entries.size)
    }

    @Test
    fun `symbols outside the Paper API are not checked`() {
        val report = analyse("1.21.4", ApiReference(ReferenceKind.METHOD, "java/util/List", "of", "()Ljava/util/List;"))
        assertEquals(0, report.referencesChecked)
    }

    @Test
    fun `SD007 fails the build for a too-new symbol and SD008 only warns`() {
        val findings = CompatibilityChecks.run(analyse("1.21.4", inherited, ApiReference(ReferenceKind.CLASS, "org/bukkit/Gone")))
        assertEquals(listOf("SD007", "SD008"), findings.map { it.checkId })
        assertEquals(Severity.ERROR, findings[0].severity)
        assertTrue(findings[0].fix.contains("apiVersion = \"1.21.11\""), findings[0].fix)
        assertEquals(Severity.WARNING, findings[1].severity)
    }

    @Test
    fun `a malformed index line is refused with its line number`() {
        val error = assertThrows<IllegalArgumentException> { PaperApiIndex.parse("anchors\ta\tb\nC\tx\t1\t00") }
        assertTrue(error.message.orEmpty().startsWith("Line 2"), error.message)
    }

    @Test
    fun `the bundled index covers the pinned anchors and knows Paper API added after the floor`() {
        val bundled = PaperApiIndex.bundled()
        assertEquals(System.getProperty("sculk.paperAnchors").split(','), bundled.anchors)
        val row = bundled.methodRow("org/bukkit/Bukkit", "forcesDefaultGameMode", "()Z")
        assertFalse(row?.present?.first() ?: true)
    }

    @Test
    fun `the reference scanner reads method, field and class references from bytecode`() {
        val found = HashMap<ApiReference, MutableSet<String>>()
        val bytes = requireNotNull(javaClass.getResourceAsStream("/studio/sculk/tooling/compat/Sample.class")).use { it.readBytes() }
        ReferenceScanner.scanClass(bytes, found)
        assertTrue(
            ApiReference(ReferenceKind.METHOD, "java/util/Collections", "emptyList", "()Ljava/util/List;") in found,
            found.keys.toString(),
        )
        assertTrue(ApiReference(ReferenceKind.FIELD, "java/lang/System", "out") in found)
        assertTrue(ApiReference(ReferenceKind.CLASS, "java/lang/StringBuilder") in found)
        assertEquals(
            setOf("studio.sculk.tooling.compat.Sample"),
            found.getValue(ApiReference(ReferenceKind.FIELD, "java/lang/System", "out")),
        )
    }
}

internal class Sample {
    fun run(): Int {
        System.out.println(StringBuilder().append(1))
        return java.util.Collections.emptyList<String>().size
    }
}
