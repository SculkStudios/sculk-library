package studio.sculk.paper

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PaperProbesTest {
    @Test
    fun `a class the server lacks is reported missing rather than thrown`() {
        assertTrue(PaperProbes.classExists("java.lang.String"))
        assertFalse(PaperProbes.classExists("io.papermc.paper.NoSuchFeature"))
    }

    @Test
    fun `members are probed by exact signature`() {
        assertTrue(PaperProbes.methodExists(String::class.java, "substring", Int::class.javaPrimitiveType ?: error("int")))
        assertFalse(PaperProbes.methodExists(String::class.java, "substring", String::class.java))
        assertTrue(PaperProbes.fieldExists(Int::class.javaObjectType, "MAX_VALUE"))
        assertFalse(PaperProbes.fieldExists(Int::class.javaObjectType, "NO_SUCH_FIELD"))
    }

    @Test
    fun `an adapter whose API is missing is never loaded`() {
        assertNull(PaperProbes.loadIf(false, Runnable::class, "io.papermc.paper.NoSuchAdapter"))
    }

    @Test
    fun `an adapter whose API is present is a new instance of the named class`() {
        val loaded = PaperProbes.loadIf(true, CharSequence::class, "java.lang.StringBuilder")
        assertTrue(loaded is StringBuilder)
    }
}
