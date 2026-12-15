package studio.sculk.economy

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.testkit.FakeBalance
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@OptIn(SculkExperimental::class, ExperimentalCoroutinesApi::class)
class ComposedPurchaseTest {
    private val buyer = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val points = FakeBalance.longs().apply { set(buyer, 50L) }
    private val receipts = AtomicInteger()
    private val refunds = AtomicInteger()

    private suspend fun charge(price: Long): SculkResult<Int> = when (val spent = points.withdraw(buyer, price)) {
        is SculkFailure -> spent
        is SculkResult.Success -> SculkResult.success(receipts.incrementAndGet())
    }

    private suspend fun refund(price: Long): SculkResult<Long?> {
        refunds.incrementAndGet()
        return points.deposit(buyer, price)
    }

    @Test
    fun `a purchase charges once, delivers with the receipt and refunds nothing`() = runTest {
        val result = purchase({ charge(30L) }, { refund(30L) }) { receipt -> SculkResult.success("crate key #$receipt") }
        assertEquals(SculkResult.success("crate key #1"), result)
        assertEquals(20L, points[buyer])
        assertEquals(0, refunds.get())
    }

    @Test
    fun `a charge that fails is returned and nothing is delivered or refunded`() = runTest {
        var delivered = false
        val result = purchase({ charge(80L) }, { refund(80L) }) {
            delivered = true
            SculkResult.ok()
        }
        assertEquals(50L, assertInstanceOf(InsufficientFunds::class.java, result).available)
        assertFalse(delivered)
        assertEquals(0, refunds.get())
    }

    @Test
    fun `a delivery that returns a failure is refunded once and carries that failure`() = runTest {
        val full = SculkFailure.InvalidInput("inventory", "room for one item", "full")
        val result = purchase<Int, Unit>({ charge(30L) }, { refund(30L) }) { full }
        val undelivered = assertInstanceOf(UndeliveredPurchase::class.java, result)
        assertTrue(undelivered.refunded, undelivered.message)
        assertSame(full, assertInstanceOf(SculkFailureException::class.java, undelivered.cause).failure)
        assertEquals(1, refunds.get())
        assertEquals(50L, points[buyer])
    }

    @Test
    fun `a delivery that throws is refunded once`() = runTest {
        val result = purchase<Int, Unit>({ charge(30L) }, { refund(30L) }) { error("reward engine down") }
        val undelivered = assertInstanceOf(UndeliveredPurchase::class.java, result)
        assertTrue(undelivered.refunded)
        assertEquals("reward engine down", undelivered.cause?.message)
        assertEquals(1, refunds.get())
        assertEquals(50L, points[buyer])
    }

    @Test
    fun `a purchase cancelled while it charges finishes the charge, refunds it and delivers nothing`() = runTest {
        val charging = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var delivered = false
        val buying = launch {
            purchase(
                charge = {
                    charging.complete(Unit)
                    release.await()
                    charge(30L)
                },
                refund = { refund(30L) },
            ) {
                delivered = true
                SculkResult.ok()
            }
        }
        charging.await()
        buying.cancel()
        release.complete(Unit)
        buying.join()
        assertTrue(buying.isCancelled)
        assertFalse(delivered)
        assertEquals(1, receipts.get(), "the charge ran to its end")
        assertEquals(1, refunds.get())
        assertEquals(50L, points[buyer])
    }

    @Test
    fun `a purchase cancelled while it delivers finishes the delivery and refunds nothing`() = runTest {
        val delivering = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var delivered = false
        val buying = launch {
            purchase({ charge(30L) }, { refund(30L) }) {
                delivering.complete(Unit)
                release.await()
                delivered = true
                SculkResult.ok()
            }
        }
        delivering.await()
        buying.cancel()
        runCurrent()
        release.complete(Unit)
        buying.cancelAndJoin()
        assertTrue(delivered)
        assertEquals(0, refunds.get())
        assertEquals(20L, points[buyer])
    }

    @Test
    fun `a refund that fails or throws leaves the buyer charged and says so`() = runTest {
        val refused = SculkFailure.OperationFailed("deposit", IllegalStateException("database down"))
        val failed = purchase<Int, Unit>({ charge(10L) }, { refused }) { error("inventory full") }
        assertSame(refused, assertInstanceOf(UndeliveredPurchase::class.java, failed).refund)

        val thrown = purchase<Int, Unit>({ charge(10L) }, { error("database down") }) { error("inventory full") }
        val undelivered = assertInstanceOf(UndeliveredPurchase::class.java, thrown)
        assertFalse(undelivered.refunded)
        assertTrue("refund failed" in undelivered.message, undelivered.message)
        assertEquals(30L, points[buyer])
    }

    @Test
    fun `many buyers racing for one balance never spend more than it held nor keep a refunded price`() = runTest {
        points.set(buyer, 30L)
        val delivered = AtomicInteger()
        val outcomes = withContext(Dispatchers.Default) {
            (1..100).map { attempt ->
                async {
                    purchase<Int, Unit>({ charge(1L) }, { refund(1L) }) {
                        if (attempt % 3 == 0) {
                            SculkFailure.InvalidInput("inventory", "room", "full")
                        } else {
                            delivered.incrementAndGet()
                            SculkResult.ok()
                        }
                    }
                }
            }.awaitAll()
        }
        assertEquals(outcomes.count { it is SculkResult.Success }, delivered.get())
        assertEquals(outcomes.count { it is UndeliveredPurchase<*> }, refunds.get())
        assertEquals(30L - delivered.get(), points[buyer], "every point is either delivered or still in the balance")
    }
}
