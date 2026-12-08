package studio.sculk.integration

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkResult

class IntegrationLoaderTest {
    private val present = "java.lang.String"

    private fun load(
        adapter: String,
        probe: String = present,
        host: IntegrationHost? = null,
        arguments: List<Pair<Class<*>, Any?>> = emptyList(),
    ): SculkResult<Greeter> = IntegrationLoader.load(
        integration = "Upstream",
        probe = probe,
        anchor = IntegrationLoaderTest::class.java,
        adapter = adapter,
        type = Greeter::class.java,
        host = host,
        arguments = arguments,
    )

    private class Host(private val enabled: Boolean?, private val version: String?) : IntegrationHost {
        override fun enabled(name: String): Boolean? = enabled

        override fun version(name: String): String? = version
    }

    @Test
    fun `an adapter whose upstream is present loads with its constructor arguments`() {
        val result = load("WorkingAdapter", arguments = listOf(String::class.java to "hello"))
        assertEquals("hello", (result as SculkResult.Success).value.greet())
    }

    @Test
    fun `a missing probe class is a missing integration and the adapter never loads`() {
        val result = load("NeverLoadedAdapter", probe = "does.not.Exist")
        assertInstanceOf(SculkFailure.MissingIntegration::class.java, result)
        assertFalse(NeverLoadedAdapter.loaded)
    }

    @Test
    fun `an installed but disabled plugin is a missing integration with the softdepend hint`() {
        val result = load("WorkingAdapter", host = Host(enabled = false, version = "1.0"), arguments = listOf(String::class.java to "x"))
        val failure = assertInstanceOf(SculkFailure.MissingIntegration::class.java, result)
        assertEquals(IntegrationLoader.NOT_READY_HINT, failure.hint)
    }

    @Test
    fun `an adapter that cannot link against a changed upstream is an incompatible integration carrying the found version`() {
        val result = load("UnlinkableAdapter", host = Host(enabled = true, version = "2.0.0"))
        val failure = assertInstanceOf(SculkFailure.IncompatibleIntegration::class.java, result)
        assertEquals("2.0.0", failure.found)
        assertInstanceOf(NoSuchMethodError::class.java, failure.cause)
        assertTrue(failure.describe().contains("Upstream 2.0.0 is not compatible"))
    }

    @Test
    fun `a failing static initialiser is an incompatible integration rather than an exception`() {
        val result = load("BrokenInitialiserAdapter")
        val failure = assertInstanceOf(SculkFailure.IncompatibleIntegration::class.java, result)
        assertInstanceOf(ExceptionInInitializerError::class.java, failure.cause)
    }

    @Test
    fun `a constructor that throws IllegalStateException means the upstream has not enabled yet`() {
        val result = load("NotReadyAdapter")
        assertEquals(IntegrationLoader.NOT_READY_HINT, assertInstanceOf(SculkFailure.MissingIntegration::class.java, result).hint)
    }

    @Test
    fun `any other constructor failure is an incompatible integration with that cause`() {
        val result = load("ChangedBehaviourAdapter")
        val failure = assertInstanceOf(SculkFailure.IncompatibleIntegration::class.java, result)
        assertInstanceOf(UnsupportedOperationException::class.java, failure.cause)
        assertEquals(null, failure.found)
    }

    @Test
    fun `an adapter missing from the jar is an operation failure naming minimize`() {
        val failure = assertInstanceOf(SculkFailure.OperationFailed::class.java, load("StrippedAdapter"))
        assertTrue(failure.hint.orEmpty().contains("minimize"))
    }

    @Test
    fun `an adapter without the expected constructor is a programmer error and throws`() {
        assertThrows<NoSuchMethodException> { load("WorkingAdapter") }
    }

    @Test
    fun `present finds a class without initialising it`() {
        assertTrue(IntegrationLoader.present(present, IntegrationLoaderTest::class.java))
        assertFalse(IntegrationLoader.present("does.not.Exist", IntegrationLoaderTest::class.java))
    }
}

interface Greeter {
    fun greet(): String
}

class WorkingAdapter(private val text: String) : Greeter {
    override fun greet(): String = text
}

class NeverLoadedAdapter : Greeter {
    override fun greet(): String = "never"

    companion object {
        @JvmStatic
        var loaded: Boolean = false
    }

    init {
        loaded = true
    }
}

class UnlinkableAdapter : Greeter {
    init {
        // What the JVM throws when an upstream method the adapter was compiled against is gone.
        throw NoSuchMethodError("net.upstream.Api.removed()V")
    }

    override fun greet(): String = "unreachable"
}

class BrokenInitialiserAdapter : Greeter {
    override fun greet(): String = VALUE

    companion object {
        private val VALUE: String =
            System.getProperty("sculk.test.never-set") ?: throw IllegalStateException("upstream static state missing")
    }
}

class NotReadyAdapter : Greeter {
    init {
        error("The API is not loaded yet.")
    }

    override fun greet(): String = "unreachable"
}

class ChangedBehaviourAdapter : Greeter {
    init {
        throw UnsupportedOperationException("upstream changed")
    }

    override fun greet(): String = "unreachable"
}
