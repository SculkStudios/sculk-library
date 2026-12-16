package studio.sculk.testkit

import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.capability.Capability
import studio.sculk.capability.CapabilityKey
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.withAsync
import studio.sculk.execution.withEntity
import studio.sculk.lifecycle.LifecyclePhase
import studio.sculk.runtime.SculkModule
import studio.sculk.runtime.SculkRuntime

class FakeRuntimeTest {
    @Test
    fun `starting walks every phase to READY and fixes the capabilities`() {
        val key = CapabilityKey<String>("test.feature", "Test feature")
        val runtime = FakeRuntime { resolve(key, Capability.Native("on")) }
        val seen = mutableListOf<LifecyclePhase>()
        LifecyclePhase.entries.filter { it in LifecyclePhase.CONFIGURE..LifecyclePhase.READY }.forEach { phase ->
            runtime.lifecycle.on(phase) { seen += phase }
        }
        runtime.start()
        assertEquals(listOf(LifecyclePhase.CONFIGURE, LifecyclePhase.LOAD, LifecyclePhase.START, LifecyclePhase.READY), seen)
        assertEquals("native", runtime.capabilities[key].level)
    }

    @Test
    fun `installing a module twice is refused`() {
        val runtime = FakeRuntime()
        val module = object : SculkModule {
            override val id = "test-module"
            var installs = 0

            override fun install(runtime: SculkRuntime) {
                installs++
            }
        }
        runtime.install(module)
        assertThrows<IllegalStateException> { runtime.install(module) }
        assertEquals(1, module.installs)
    }

    @Test
    fun `on Folia an entity's thread does not own the global context`() {
        val zombie = FakeEntity("Zombie")
        val folia = FakeRuntime(platform = FakeRuntime.folia())
        val result = folia.executor.run { withEntity(zombie) { folia.executor.owns(studio.sculk.execution.ExecutionContext.Global) } }
        assertEquals(false, (result as studio.sculk.execution.EntityResult.Ran).value)
    }

    @Test
    fun `withEntity on a removed entity reports Gone instead of running`() {
        val zombie = FakeEntity("Zombie")
        val runtime = FakeRuntime()
        runtime.executor.remove(zombie)
        val result = runtime.executor.run { withEntity(zombie) { "ran" } }
        assertTrue(result is studio.sculk.execution.EntityResult.Gone, "expected Gone, got $result")
    }

    @Test
    fun `a failing coroutine is logged against the plugin, and closing reports instead of throwing`() {
        val runtime = FakeRuntime(name = "Shop")
        runtime.start()
        runtime.scope.launch { error("broken") }
        runtime.executor.tick()
        runtime.scope.resources.onClose { error("close failed") }
        runtime.close()
        val errors = runtime.logged.errors.map { it.message }
        assertEquals(listOf("A coroutine in Shop failed.", "Closing Shop's resources failed; shutdown continued."), errors)
        assertEquals(LifecyclePhase.STOPPED, runtime.lifecycle.phase)
    }

    @Test
    fun `a class missing while a runtime closes is logged and every later step still runs`() {
        val runtime = FakeRuntime(name = "Shop")
        runtime.start()
        runtime.lifecycle.on(LifecyclePhase.STOPPING) { throw NoClassDefFoundError("shop/Farewell") }
        runtime.scope.resources.onClose { throw NoClassDefFoundError("shop/Store") }
        runtime.close()
        assertEquals(
            listOf("Running Shop's shutdown actions failed; shutdown continued.", "Closing Shop's resources failed; shutdown continued."),
            runtime.logged.errors.map { it.message },
        )
        val late = object : SculkExecutor.Work {
            override fun run() = Unit
        }
        assertThrows<IllegalStateException>("the executor has shut down") { runtime.executor.schedule(ExecutionContext.Global, 1, late) }
        assertEquals(LifecyclePhase.STOPPED, runtime.lifecycle.phase)
    }

    @Test
    fun `stopping a runtime whose start failed runs its shutdown actions but none of its startup actions`() {
        val runtime = FakeRuntime()
        val seen = mutableListOf<String>()
        runtime.lifecycle.on(LifecyclePhase.START) { seen += "register commands" }
        runtime.lifecycle.on(LifecyclePhase.STOPPING) { seen += "save data" }
        runtime.lifecycle.advance(LifecyclePhase.CONFIGURE)
        runtime.close()
        runtime.close()
        assertEquals(listOf("save data"), seen)
        assertEquals(LifecyclePhase.STOPPED, runtime.lifecycle.phase)
    }

    @Test
    fun `a failing shutdown action is logged and the scope still closes`() {
        val runtime = FakeRuntime()
        runtime.start()
        runtime.lifecycle.on(LifecyclePhase.STOPPING) { error("save failed") }
        runtime.close()
        assertTrue(runtime.scope.isClosed)
        assertEquals(listOf("Running TestPlugin's shutdown actions failed; shutdown continued."), runtime.logged.errors.map { it.message })
    }

    @Test
    fun `a module whose install fails can be installed again once fixed`() {
        val runtime = FakeRuntime()
        var broken = true
        val module = object : SculkModule {
            override val id = "flaky"

            override fun install(runtime: SculkRuntime) {
                check(!broken) { "not yet" }
            }
        }
        assertThrows<IllegalStateException> { runtime.install(module) }
        broken = false
        runtime.install(module)
        assertTrue("flaky" in runtime.diagnostics().render())
    }

    @Test
    fun `closing retires pending work once, never runs it and refuses more`() {
        val runtime = FakeRuntime()
        runtime.start()
        var runs = 0
        var retirements = 0
        val work = object : SculkExecutor.Work {
            override fun run() {
                runs++
            }

            override fun retired() {
                retirements++
            }
        }
        runtime.executor.schedule(ExecutionContext.Global, 1, work)
        runtime.close()
        runtime.executor.tick(3)
        assertEquals(listOf(0, 1), listOf(runs, retirements))
        assertThrows<IllegalStateException> { runtime.executor.schedule(ExecutionContext.Global, 1, work) }
        assertEquals(listOf(0, 1), listOf(runs, retirements))
    }

    @Test
    fun `proxy work owns both proxy contexts, so switching between them takes no tick`() {
        val runtime = FakeRuntime(platform = FakeRuntime.velocity())
        val executor = runtime.executor
        for (start in listOf(ExecutionContext.Proxy, ExecutionContext.Async)) {
            val ticks = executor.run {
                withContext(runtime.scope.execution.dispatcher(start)) {
                    assertTrue(executor.owns(ExecutionContext.Proxy) && executor.owns(ExecutionContext.Async))
                    assertFalse(executor.owns(ExecutionContext.Global))
                    val before = executor.currentTick
                    withAsync { }
                    withContext(runtime.scope.execution.dispatcher(ExecutionContext.Proxy)) { }
                    executor.currentTick - before
                }
            }
            assertEquals(0L, ticks, "from $start")
        }
        assertFalse(executor.owns(ExecutionContext.Proxy), "nothing is owned outside a tick")
    }

    @Test
    fun `a server's main thread does not own a context its platform lacks`() {
        for (model in listOf(FakeExecutor.ThreadModel.SINGLE_THREAD, FakeExecutor.ThreadModel.REGIONIZED)) {
            val executor = FakeExecutor(model)
            assertFalse(executor.supports(ExecutionContext.Proxy))
            assertFalse(executor.run { executor.owns(ExecutionContext.Proxy) }, "$model")
        }
    }

    @Test
    fun `diagnostics name the platform and its Minecraft version`() {
        val runtime = FakeRuntime(platform = FakeRuntime.canvas())
        runtime.start()
        val text = runtime.diagnostics().render()
        assertTrue("Platform            CANVAS (Fake Canvas)" in text, text)
        assertTrue("Minecraft           26.3" in text, text)
    }
}
