@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.execution

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.testkit.FakeExecutor
import studio.sculk.testkit.FakeRuntime
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Timeout(85)
class ScopeDrainTest {
    private val pool = Workers()
    private val actors = Executors.newFixedThreadPool(12) { Thread(it).apply { isDaemon = true } }
    private val errors = ConcurrentLinkedQueue<Throwable>()

    private fun root(executor: SculkExecutor = pool) = SculkScope.root("root", executor) { errors.add(it) }

    @AfterEach
    fun stop() {
        actors.shutdownNow()
        pool.stop()
    }

    private class Workers(size: Int = 8) : SculkExecutor {
        private val threads = Executors.newScheduledThreadPool(size) { Thread(it).apply { isDaemon = true } }
        private val owned = ThreadLocal.withInitial { false }
        val tracker = TaskTracker("drain tests")
        val stale = ConcurrentLinkedQueue<String>()

        @Volatile
        var gate: CountDownLatch? = null

        @Volatile
        var probe: () -> Unit = {}

        override val platform = "workers"
        override val regionShift = SectionPosition.DEFAULT_SHIFT

        override fun supports(context: ExecutionContext): Boolean {
            probe()
            return true
        }

        override fun owns(context: ExecutionContext) = owned.get()

        override fun schedule(context: ExecutionContext, delayTicks: Int, work: SculkExecutor.Work): SculkHandle =
            tracker.submit(work, false, context) { task ->
                val body = Runnable {
                    gate?.let { check(it.await(20, TimeUnit.SECONDS)) }
                    owned.set(true)
                    try {
                        task.run()
                    } finally {
                        owned.remove()
                        val held = RunningCoroutine.heldByThisThread()
                        if (held.isNotEmpty()) stale.add(held.toString())
                    }
                }
                val future = threads.schedule(body, delayTicks.toLong(), TimeUnit.MILLISECONDS)
                return@submit { future.cancel(false) }
            }

        override fun scheduleRepeating(
            context: ExecutionContext,
            delayTicks: Int,
            periodTicks: Int,
            work: SculkExecutor.Work,
        ): SculkHandle = error("No repeating tasks")

        fun stop() {
            gate?.countDown()
            tracker.shutdown()
            threads.shutdownNow()
        }
    }

    private fun CountDownLatch.reached() = check(await(4, TimeUnit.SECONDS)) { "gate not reached" }

    @Test
    fun `a second external close waits for the same root drain`() {
        val scope = root()
        val saving = CountDownLatch(1)
        val finish = CompletableDeferred<Unit>()
        val closed = AtomicInteger()
        scope.resources.onClose { closed.incrementAndGet() }
        scope.onClose(2.seconds) {
            saving.countDown()
            finish.await()
        }
        val first = actors.submit { scope.close() }
        saving.reached()
        val second = actors.submit<Boolean> {
            scope.close()
            closed.get() == 1
        }
        val early = try {
            !second.get(150, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            false
        } finally {
            finish.complete(Unit)
        }
        first.get(3, TimeUnit.SECONDS)
        check(second.get() && !early && closed.get() == 1) { "second close returned before save and resource close" }
    }

    @Test
    fun `an interrupted root waiter keeps resources open through the save`() {
        val scope = root()
        val saving = CountDownLatch(1)
        val finish = CompletableDeferred<Unit>()
        val closed = AtomicBoolean()
        val failed = AtomicReference<Throwable>()
        val restored = AtomicBoolean()
        val done = CountDownLatch(1)
        scope.resources.onClose {
            check(!Thread.currentThread().isInterrupted)
            closed.set(true)
        }
        scope.onClose(2.seconds) {
            saving.countDown()
            finish.await()
            done.countDown()
        }
        val closer = thread(isDaemon = true) {
            runCatching { scope.close() }.exceptionOrNull()?.let(failed::set)
            restored.set(Thread.currentThread().isInterrupted)
        }
        saving.reached()
        closer.interrupt()
        closer.join(200)
        val early = closed.get()
        finish.complete(Unit)
        done.reached()
        closer.join(3000)
        check(restored.get() && failed.get() == null && !early && !closer.isAlive && closed.get()) {
            "closed during save=$early exception=${failed.get()} errors=$errors"
        }
    }

    @Test
    fun `retiring a suspended drain reports its unstarted save`() {
        val fake = FakeExecutor()
        val scope = root(fake)
        val child = scope.child("session")
        val saved = AtomicInteger()
        val closed = CountDownLatch(1)
        child.resources.onClose { closed.countDown() }
        repeat(2) { child.onClose(1.seconds) { saved.incrementAndGet() } }
        child.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { delayTicks(20) }
            }
        }
        child.close()
        fake.tick()
        check(fake.pendingCount == 1 && closed.count == 1L)
        fake.shutdown()
        closed.reached()
        scope.close()
        check(saved.get() == 0 && errors.size == 2 && errors.all { "session" in it.message.orEmpty() }) {
            "saved=$saved closed=${closed.count == 0L} failures=$errors"
        }
    }

    @Test
    fun `a nested context does not wait for itself`() {
        val outcomes = mutableListOf<String>()
        for (kind in listOf("named", "default", "noncancellable", "runBlocking", "undispatched", "unconfined")) {
            val scope = root()
            val saved = AtomicInteger()
            val returned = CountDownLatch(1)
            scope.onClose(1.seconds) { saved.incrementAndGet() }
            val caller = scope.launch {
                try {
                    when (kind) {
                        "named" -> withContext(CoroutineName("nested")) { scope.close() }

                        "default" -> withContext(Dispatchers.Default) {
                            delay(1)
                            scope.close()
                        }

                        "noncancellable" -> withContext(NonCancellable) {
                            delay(1)
                            scope.close()
                        }

                        "runBlocking" -> runBlocking { scope.close() }

                        "undispatched" -> launch(start = CoroutineStart.UNDISPATCHED) { scope.close() }

                        "unconfined" -> withContext(Dispatchers.Unconfined) { scope.close() }
                    }
                } finally {
                    returned.countDown()
                }
            }
            returned.reached()
            runBlocking { caller.join() }
            if (errors.isNotEmpty() || saved.get() != 1) outcomes += "$kind $errors"
            errors.clear()
        }
        check(outcomes.isEmpty()) { outcomes.toString() }
    }

    @Test
    fun `thread frames restore after nested starts context switches and throws`() {
        val scope = root()
        repeat(10) {
            val job = scope.async(Dispatchers.Unconfined) {
                val outer = checkNotNull(currentCoroutineContext()[Job])
                check(outer in RunningCoroutine.heldByThisThread())
                val inner = scope.async(start = CoroutineStart.UNDISPATCHED) {
                    check(outer in RunningCoroutine.heldByThisThread())
                    withContext(CoroutineName("hop")) {
                        withContext(Dispatchers.Default) { delay(1) }
                        error("expected")
                    }
                }
                check(runCatching { inner.await() }.exceptionOrNull()?.message == "expected")
                val frames = RunningCoroutine.heldByThisThread()
                check(outer in frames) { "missing outer=$outer frames=$frames" }
                if (inner in frames) {
                    check(inner.isCompleted) { "active inner=$inner frames=$frames" }
                }
            }
            runBlocking { job.await() }
            check(RunningCoroutine.heldByThisThread().isEmpty())
        }
        scope.close()
        check(pool.stale.isEmpty()) { pool.stale.toString() }
    }

    @Test
    fun `checking platform support never runs under the tree monitor`() {
        val scope = root()
        val lock = scope.tree
        val held = AtomicBoolean()
        pool.probe = { if (Thread.holdsLock(lock)) held.set(true) }
        scope.onClose { }
        scope.close()
        check(!held.get()) { "executor.supports called with tree locked" }
    }

    @Test
    fun `the root never skips cancellation when an inline caller meets retirement`() {
        val fake = FakeExecutor()
        val scope = root(fake)
        val other = scope.launch(start = CoroutineStart.UNDISPATCHED) { awaitCancellation() }
        scope.onClose(1.seconds) { error("retired") }
        fake.shutdown()
        val caller = scope.launch(Dispatchers.Unconfined) { scope.close() }
        check(caller.isCancelled && other.isCancelled && scope.job.isCancelled) { "active job after refusal, failures=$errors" }
        runBlocking { other.join() }
        check(errors.single() is SculkFailureException)
    }

    @Test
    fun `a retired executor does not take a store from a running child save`() {
        val scope = root()
        val child = scope.child("player")
        val active = AtomicBoolean()
        val closedEarly = AtomicInteger()
        val closed = AtomicInteger()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val exited = CountDownLatch(1)
        for (owner in listOf(scope, child)) {
            owner.resources.onClose {
                if (active.get()) closedEarly.incrementAndGet()
                closed.incrementAndGet()
            }
        }
        child.onClose(2.seconds) {
            active.set(true)
            started.countDown()
            try {
                release.reached()
            } finally {
                active.set(false)
                exited.countDown()
            }
        }
        child.close()
        started.reached()
        pool.tracker.shutdown()
        val stop = actors.submit { scope.close() }
        try {
            stop.get(250, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            // A correct waiter stays blocked until release.
        } finally {
            release.countDown()
        }
        exited.reached()
        stop.get(3, TimeUnit.SECONDS)
        check(closedEarly.get() == 0 && closed.get() == 2) { "closed during save=$closedEarly total=$closed errors=$errors" }
    }

    @Test
    fun `each level reads the budgets of its direct children a constant number of times`() {
        val scope = root()
        var visits = 0
        var plan = DrainPlan(scope, listOf(CloseAction(1.seconds) {}), emptyList(), emptyList())
        repeat(100) {
            val child = plan
            val children = object : AbstractList<DrainPlan>() {
                override val size = 1

                override fun get(index: Int): DrainPlan {
                    visits++
                    return child
                }
            }
            plan = DrainPlan(scope, emptyList(), children, emptyList())
        }
        repeat(100) { check(plan.limit == 2.seconds) }
        check(visits <= 300) { "Visited $visits branches for a chain of 100" }
        scope.close()
    }

    @Test
    fun `five thousand pending players each have one edge to their nearest draining ancestor`() {
        val root = root()
        val rounds = List(50) { root.child("round$it") }
        val release = CountDownLatch(1)
        val saves = AtomicInteger()
        val closed = AtomicInteger()
        pool.gate = release
        repeat(5000) { index ->
            val player = rounds[index % rounds.size].child("player$index")
            player.onClose(10.seconds) { saves.incrementAndGet() }
            player.resources.onClose { closed.incrementAndGet() }
            player.close()
        }
        val snapshot = AtomicReference<DrainPlan>()
        pool.probe = {
            synchronized(root.tree) { snapshot.compareAndSet(null, root.plan) }
            release.countDown()
        }
        root.close()
        val plan = checkNotNull(snapshot.get())
        check(plan.pending.isEmpty() && plan.children.size == rounds.size)
        check(plan.children.all { it.pending.size == 100 && it.children.isEmpty() })
        check(plan.children.flatMap { it.pending }.toSet().size == 5000)
        check(saves.get() == 5000 && closed.get() == 5000 && errors.isEmpty()) { "saved=$saves closed=$closed errors=$errors" }
    }

    @Test
    fun `a blocking save that outlasts its own budget is reported`() {
        val scope = root()
        val older = CountDownLatch(1)
        val released = CountDownLatch(1)
        scope.onClose(2.seconds) { older.countDown() }
        scope.onClose(250.milliseconds) {
            older.reached()
            released.countDown()
        }
        scope.close()
        released.reached()
        val timeout = (errors.single() as SculkFailureException).failure as SculkFailure.Timeout
        check(timeout.limit == 250.milliseconds)
    }

    @Test
    fun `an overrun is reported even when the save occupies the last worker`() {
        val single = Workers(1)
        try {
            val scope = root(single)
            val older = AtomicBoolean()
            scope.onClose(2.seconds) { older.set(true) }
            scope.onClose(100.milliseconds) { CountDownLatch(1).await(250, TimeUnit.MILLISECONDS) }
            scope.close()
            check(older.get())
            val timeout = (errors.single() as SculkFailureException).failure as SculkFailure.Timeout
            check(timeout.limit == 100.milliseconds)
        } finally {
            single.stop()
        }
    }

    @Test
    fun `a concurrent runtime shutdown cannot retire a root save in progress`() {
        val runtime = FakeRuntime()
        runtime.start()
        val saving = CountDownLatch(1)
        val release = CompletableDeferred<Unit>()
        val saved = AtomicInteger()
        runtime.scope.onClose(1.seconds) { saved.incrementAndGet() }
        runtime.scope.onClose(1.seconds) {
            saving.countDown()
            release.await()
            saved.incrementAndGet()
        }
        val first = actors.submit { runtime.scope.close() }
        saving.reached()
        val second = actors.submit { runtime.close() }
        try {
            second.get(200, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            // The first drain still has both saves to finish.
        } finally {
            release.complete(Unit)
        }
        first.get(4, TimeUnit.SECONDS)
        second.get(4, TimeUnit.SECONDS)
        check(saved.get() == 2) { "saved=$saved log=${runtime.logged.entries}" }
    }

    @Test
    fun `a resource callback closing the root does not join its own cleanup`() {
        val root = root()
        val child = root.child("session")
        val events = ConcurrentLinkedQueue<String>()
        val done = CountDownLatch(1)
        root.onClose(1.seconds) { events.add("root saved") }
        child.onClose(1.seconds) { events.add("session saved") }
        child.resources.onClose {
            root.close()
            events.add("returned")
            done.countDown()
        }
        child.close()
        done.reached()
        check(events.toList() == listOf("session saved", "root saved", "returned") && errors.isEmpty()) {
            "events=$events failures=$errors"
        }
    }

    @Test
    fun `a root save reentering close returns to finish its write`() {
        val scope = root()
        val events = ConcurrentLinkedQueue<String>()
        scope.resources.onClose { events.add("closed") }
        scope.onClose(1.seconds) {
            scope.close()
            events.add("saved")
        }
        scope.close()
        check(events.toList() == listOf("saved", "closed") && errors.isEmpty()) { "events=$events failures=$errors" }
    }

    @Test
    fun `a grandchild save can close the root without rejoining its own drain`() {
        val root = root()
        val round = root.child("round")
        val player = round.child("player")
        val saved = ConcurrentLinkedQueue<String>()
        val returned = CountDownLatch(1)
        root.onClose(1.seconds) { saved.add("root") }
        round.onClose(1.seconds) { saved.add("round") }
        player.onClose(1.seconds) {
            saved.add("player")
            root.close()
            returned.countDown()
        }
        player.close()
        returned.reached()
        check(saved.toList() == listOf("player", "round", "root") && errors.isEmpty()) {
            "saves=$saved failures=$errors"
        }
    }

    private class Node(val scope: SculkScope, val parent: Node?, val count: Int) {
        val closed = AtomicInteger()
        val next = AtomicInteger(count - 1)
        val finallyDone = AtomicBoolean()
        val active = AtomicInteger()
        val children = mutableListOf<Node>()
        val calls = List(count) { AtomicInteger() }

        fun storesOpen(): Boolean = closed.get() == 0 && (parent?.storesOpen() ?: true)
    }

    @Test
    fun `seeded trees drain once in order despite racing closes failures and timeouts`() {
        runTrees(0x51C01D, 60)
    }

    private fun runTrees(seed: Int, rounds: Int) {
        val random = Random(seed)
        var scopes = 0
        var actions = 0
        var thrown = 0
        var overruns = 0
        var racers = 0
        val violations = ConcurrentLinkedQueue<String>()
        repeat(rounds) { round ->
            val nodes = mutableListOf<Node>()
            val root = root()
            val fromSave = round % 3 == 0
            val n = random.nextInt(3, 14)
            val caller = if (fromSave) random.nextInt(1, n) else -1
            val returned = CountDownLatch(if (fromSave) 1 else 0)
            var failures = 0
            var expired = 0
            fun requireAt(ok: Boolean, why: String) {
                if (!ok) violations.add("seed=$seed round=$round caller=$caller $why")
            }
            repeat(n) { index ->
                val parent = if (index == 0) null else nodes.random(random)
                val scope = parent?.scope?.child("n$index") ?: root
                val node = Node(scope, parent, random.nextInt(1, 4))
                parent?.children?.add(node)
                nodes += node
                scopes++
                val unwind = random.nextLong(0, 3)
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            delay(unwind)
                            node.finallyDone.set(true)
                        }
                    }
                }
                scope.resources.onClose {
                    requireAt(node.active.get() == 0 && node.next.get() == -1, "resource early ${scope.name}")
                    node.closed.incrementAndGet()
                }
                repeat(node.count) { slot ->
                    actions++
                    val self = index == caller && slot == node.count - 1
                    val mode = if (self) 0 else random.nextInt(100)
                    val length = random.nextLong(0, 4)
                    val overrun = mode == 99
                    val fail = mode in 85..98
                    if (overrun) expired++
                    if (fail) failures++
                    scope.onClose(if (overrun) 75.milliseconds else 1.seconds) {
                        val id = "${scope.name}#$slot"
                        requireAt(pool.owns(ExecutionContext.Async), "ownership $id")
                        requireAt(node.finallyDone.get(), "finally late $id")
                        requireAt(node.calls[slot].incrementAndGet() == 1, "duplicate $id")
                        requireAt(node.next.getAndDecrement() == slot && node.active.get() == 0, "order $id")
                        requireAt(node.children.all { it.next.get() == -1 && it.active.get() == 0 }, "parent first $id")
                        requireAt(node.storesOpen(), "started after close $id")
                        if (overrun) awaitCancellation()
                        node.active.incrementAndGet()
                        try {
                            delay(length)
                            if (fail) error("injected $id")
                        } finally {
                            requireAt(node.storesOpen(), "store closed in $id")
                            node.active.decrementAndGet()
                        }
                        if (self) {
                            root.close()
                            returned.countDown()
                        }
                    }
                }
            }
            thrown += failures
            overruns += expired
            val start = CountDownLatch(1)
            val targets = MutableList(random.nextInt(2, 9)) { random.nextInt(1, n) }
            if (fromSave) targets += caller else targets += 0
            racers += targets.size
            val tasks = targets.shuffled(random).map { id ->
                val nanos = random.nextLong(0, 600_000)
                actors.submit {
                    start.reached()
                    LockSupport.parkNanos(nanos)
                    nodes[id].scope.close()
                }
            }
            try {
                start.countDown()
                tasks.forEach { it.get(5, TimeUnit.SECONDS) }
                returned.reached()
                root.close()
                for (node in nodes) {
                    requireAt(node.closed.get() == 1, "closes=${node.closed} ${node.scope.name}")
                    requireAt(node.calls.all { it.get() == 1 }, "calls=${node.calls} ${node.scope.name}")
                    requireAt(node.scope.job.isCompleted, "job still running ${node.scope.name}")
                }
                val reports = errors.map { (it as? SculkFailureException)?.failure }
                val failed = reports.count { it is SculkFailure.OperationFailed && it.cause.message.orEmpty().startsWith("injected") }
                val timed = reports.count { it is SculkFailure.Timeout && it.operation.startsWith("A close action") }
                requireAt(
                    failed == failures && timed == expired && errors.size == failed + timed,
                    "reports=$errors expected=$failures+$expired",
                )
                errors.clear()
            } catch (problem: Throwable) {
                throw AssertionError("seed=$seed round=$round targets=$targets errors=$errors violations=$violations", problem)
            }
        }
        println("seed=$seed rounds=$rounds nodes=$scopes actions=$actions racers=$racers throws=$thrown overruns=$overruns")
        check(violations.isEmpty() && pool.stale.isEmpty()) { "failures=${violations.size} ${violations.take(8)} stale=${pool.stale}" }
    }

    @Test
    fun `retirement before workers enter reports all skipped owners`() {
        val seed = 0xD0E
        val random = Random(seed)
        repeat(10) { round ->
            val workers = Workers()
            val gate = CountDownLatch(1)
            workers.gate = gate
            try {
                val root = root(workers)
                val scopes = mutableListOf(root)
                repeat(random.nextInt(2, 11)) { scopes += scopes.random(random).child("s$it") }
                val closed = AtomicInteger()
                val ran = AtomicInteger()
                for (scope in scopes) {
                    scope.resources.onClose { closed.incrementAndGet() }
                    scope.onClose(1.seconds) { ran.incrementAndGet() }
                }
                val chosen = scopes.shuffled(random).take(4) + root
                val closes = chosen.map { actors.submit { it.close() } }
                workers.tracker.shutdown()
                closes.forEach { it.get(3, TimeUnit.SECONDS) }
                val reports = errors.joinToString()
                check(
                    closed.get() == scopes.size && ran.get() == 0 &&
                        scopes.all { "'${it.name}'" in reports },
                ) {
                    "seed=$seed round=$round ran=$ran closed=$closed owners=${scopes.map { it.name }} reports=$reports"
                }
                errors.clear()
            } finally {
                gate.countDown()
                workers.stop()
            }
        }
    }
}
