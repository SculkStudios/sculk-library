package studio.sculk.resourcepack.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PackFormatTableTest {
    @Test
    fun `every Paper anchor gradle-servers-json pins is an anchored row`() {
        val anchors = System.getProperty("sculk.paperAnchors").split(',')
        anchors.forEach { version ->
            val row = PackFormatTable.row(version)
            assertTrue(row != null && row.anchored, "$version needs an anchored row in src/data/pack-formats.tsv")
        }
        assertEquals(anchors.sorted(), PackFormatTable.ANCHORS.map { it.version }.sorted())
    }

    @Test
    fun `the anchors carry the formats read from their server jars`() {
        assertEquals(
            listOf("1.21.4=46", "1.21.11=75", "26.1.2=84", "26.2=88", "26.3=97.1"),
            PackFormatTable.ANCHORS.map { "${it.version}=${it.format}" },
        )
        assertEquals(PackFormatNumber(97, 1), PackFormatTable.NEWEST_ANCHORED)
    }

    @Test
    fun `26-4 is known as format 104 but is not an anchor until Paper 26-4 is stable`() {
        val row = PackFormatTable.row("26.4")
        assertEquals(PackFormatNumber(104), row?.format)
        assertFalse(row?.anchored ?: true)
    }

    @Test
    fun `a version between rows takes the row below and rows are in version order`() {
        assertEquals(PackFormatNumber(64), PackFormatTable.formatOf("1.21.8"))
        assertEquals(PackFormatNumber(69), PackFormatTable.formatOf("1.21.10"))
        assertEquals(PackFormatNumber(46), PackFormatTable.formatOf("1.20.1"))
        val versions = PackFormatTable.ROWS.map { it.version }
        assertEquals(versions.sortedWith(PackFormatTable::compareVersions), versions)
        val formats = PackFormatTable.ROWS.map { it.format }
        assertEquals(formats.sorted(), formats)
    }
}
