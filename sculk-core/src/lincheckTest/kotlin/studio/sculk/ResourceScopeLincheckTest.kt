package studio.sculk

import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.lincheck.checkInterleavings
import studio.sculk.lincheck.checkModel
import studio.sculk.lincheck.checkStress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@Param(name = "resource", gen = IntGen::class, conf = "0:2")
class ResourceScopeLincheckTest {
    private val scope = ResourceScope.root("plugin")
    private val resources = List(RESOURCES) { AutoCloseable {} }

    @Operation
    fun own(@Param(name = "resource") index: Int): Boolean = try {
        scope.own(resources[index])
        true
    } catch (_: IllegalStateException) {
        false
    }

    @Operation
    fun release(@Param(name = "resource") index: Int) = scope.release(resources[index])

    @Operation
    fun close() = scope.close()

    @Test
    fun `owning, releasing and closing from many threads behaves as some order of them run one at a time`() = checkModel(this::class)

    @Test
    fun `owning, releasing and closing under real thread contention behaves as some order of them run one at a time`() =
        checkStress(this::class)

    @Test
    fun `a resource handed to a scope that is closing on another thread is closed exactly once`() = checkInterleavings {
        val scope = ResourceScope.root("plugin")
        val early = AtomicInteger()
        val late = AtomicInteger()
        scope.own(AutoCloseable { early.incrementAndGet() })
        val owner = thread {
            try {
                scope.own(AutoCloseable { late.incrementAndGet() })
            } catch (_: IllegalStateException) {
                // Refused because the scope closed first; the resource was closed instead.
            }
        }
        val closer = thread { scope.close() }
        owner.join()
        closer.join()
        assertEquals(1, early.get())
        assertEquals(1, late.get())
    }

    @Test
    fun `a child scope closed by itself and by its parent at once closes its resources exactly once`() = checkInterleavings {
        val parent = ResourceScope.root("plugin")
        val child = parent.child("player")
        val closes = AtomicInteger()
        child.own(AutoCloseable { closes.incrementAndGet() })
        val first = thread { child.close() }
        val second = thread { parent.close() }
        first.join()
        second.join()
        assertEquals(1, closes.get())
    }

    private companion object {
        const val RESOURCES = 3
    }
}
