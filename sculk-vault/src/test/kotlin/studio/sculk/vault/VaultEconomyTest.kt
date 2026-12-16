package studio.sculk.vault

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.currentExecution
import studio.sculk.execution.withEntity
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakeExecutor
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration.Companion.seconds

class VaultEconomyTest {
    private val alex = UUID.randomUUID()
    private val sam = UUID.randomUUID()

    @Test
    fun `without the Vault plugin neither API loads`() {
        assertInstanceOf(SculkFailure.MissingIntegration::class.java, Backends.unlocked("Test"))
        assertInstanceOf(SculkFailure.MissingIntegration::class.java, Backends.legacy())
    }

    @Test
    fun `VaultUnlocked is preferred while its provider is registered, then legacy Vault`() = runTest {
        val unlocked = Ledger(EconomyApi.VAULT_UNLOCKED, registered = false)
        val legacy = Ledger(EconomyApi.VAULT)
        val economy = VaultEconomy(EmptyCoroutineContext, listOf(unlocked, legacy))
        assertEquals(EconomyApi.VAULT, economy.api)

        unlocked.registered = true
        assertEquals(EconomyApi.VAULT_UNLOCKED, economy.api)
        assertEquals("ledger-VAULT_UNLOCKED", economy.providerName)
    }

    @Test
    fun `with no provider registered every operation is an unsupported capability`() = runTest {
        val economy = VaultEconomy(EmptyCoroutineContext, listOf(Ledger(EconomyApi.VAULT, registered = false)))
        assertNull(economy.api)
        assertInstanceOf(SculkFailure.UnsupportedCapability::class.java, economy.balance(alex))
    }

    @Test
    fun `a named currency over a one-currency provider is refused before it reaches the provider`() = runTest {
        val legacy = Ledger(EconomyApi.VAULT)
        val economy = VaultEconomy(EmptyCoroutineContext, listOf(legacy))
        assertInstanceOf(SculkFailure.UnsupportedCapability::class.java, economy.deposit(alex, BigDecimal.TEN, "gems"))
        assertEquals(0, legacy.calls)
    }

    @Test
    fun `an amount that is not positive is invalid input`() = runTest {
        val economy = VaultEconomy(EmptyCoroutineContext, listOf(Ledger(EconomyApi.VAULT)))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, economy.withdraw(alex, BigDecimal.ZERO))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, economy.has(alex, BigDecimal("-1")))
    }

    @Test
    fun `a refused withdrawal carries the provider's reason`() = runTest {
        val economy = VaultEconomy(EmptyCoroutineContext, listOf(Ledger(EconomyApi.VAULT)))
        val failure = assertInstanceOf(EconomyFailure::class.java, economy.withdraw(alex, BigDecimal.ONE))
        assertEquals("insufficient funds", failure.reason)
    }

    @Test
    fun `a legacy transfer withdraws then deposits`() = runTest {
        val legacy = Ledger(EconomyApi.VAULT).apply { balances[alex] = BigDecimal("5") }
        val economy = VaultEconomy(EmptyCoroutineContext, listOf(legacy))
        economy.transfer(alex, sam, BigDecimal("2")).getOrThrow()
        assertEquals(BigDecimal("3"), legacy.balances[alex])
        assertEquals(BigDecimal("2"), legacy.balances[sam])
    }

    @Test
    fun `a legacy transfer whose deposit is refused puts the money back`() = runTest {
        val legacy = Ledger(EconomyApi.VAULT).apply {
            balances[alex] = BigDecimal("5")
            refuseDepositsTo += sam
        }
        val economy = VaultEconomy(EmptyCoroutineContext, listOf(legacy))
        assertInstanceOf(EconomyFailure::class.java, economy.transfer(alex, sam, BigDecimal("2")))
        assertEquals(BigDecimal("5"), legacy.balances[alex])
    }

    @Test
    fun `a legacy transfer whose caller is cancelled between withdrawal and deposit still lands the money`() = runTest {
        val gate = CompletableFuture<Unit>()
        val legacy = Ledger(EconomyApi.VAULT, depositGate = gate).apply { balances[alex] = BigDecimal("5") }
        val economy = VaultEconomy(EmptyCoroutineContext, listOf(legacy))
        val outcome = CompletableDeferred<SculkResult<Unit>>()
        val caller = launch { outcome.complete(economy.transfer(alex, sam, BigDecimal("2"))) }
        testScheduler.runCurrent()
        assertEquals(BigDecimal("3"), legacy.balances[alex])

        caller.cancel()
        gate.complete(Unit)
        caller.join()

        outcome.await().getOrThrow()
        assertEquals(BigDecimal("2"), legacy.balances[sam])
        assertEquals(BigDecimal("5"), legacy.balances.values.fold(BigDecimal.ZERO, BigDecimal::add))
    }

    @Test
    fun `a cancelled caller neither cancels the provider's answer nor loses the outcome of a deposit`() = runTest {
        val gate = CompletableFuture<Unit>()
        val unlocked = Ledger(EconomyApi.VAULT_UNLOCKED, depositGate = gate)
        val economy = VaultEconomy(EmptyCoroutineContext, listOf(unlocked))
        val outcome = CompletableDeferred<SculkResult<BigDecimal?>>()
        val caller = launch { outcome.complete(economy.deposit(alex, BigDecimal("4"))) }
        testScheduler.runCurrent()

        caller.cancel()
        gate.complete(Unit)
        caller.join()

        assertFalse(unlocked.lastDeposit?.isCancelled ?: true)
        assertEquals(BigDecimal("4"), outcome.await().getOrThrow())
        assertEquals(BigDecimal("4"), unlocked.balances[alex])
    }

    @Test
    fun `a provider that never answers a money call times out even though the call ignores cancellation`() = runTest {
        val never = CompletableFuture<Unit>()
        val unlocked = Ledger(EconomyApi.VAULT_UNLOCKED, depositGate = never)
        val economy = VaultEconomy(EmptyCoroutineContext, listOf(unlocked), providerTimeout = 5.seconds)
        val failure = assertInstanceOf(SculkFailure.Timeout::class.java, economy.deposit(alex, BigDecimal.ONE))
        assertEquals(5.seconds, failure.limit)
        assertTrue("unknown" in failure.describe(), failure.describe())
    }

    @Test
    fun `a legacy transfer whose deposit times out is not refunded, since the deposit may still land`() = runTest {
        val never = CompletableFuture<Unit>()
        val legacy = Ledger(EconomyApi.VAULT, depositGate = never).apply { balances[alex] = BigDecimal("5") }
        val economy = VaultEconomy(EmptyCoroutineContext, listOf(legacy), providerTimeout = 5.seconds)
        val failure = assertInstanceOf(SculkFailure.Timeout::class.java, economy.transfer(alex, sam, BigDecimal("2")))
        assertTrue("nothing was refunded" in failure.describe(), failure.describe())
        assertEquals(BigDecimal("3"), legacy.balances[alex])
    }

    @Test
    fun `a legacy transfer whose deposit crashed after crediting is not refunded, and names both accounts`() = runTest {
        val legacy = Ledger(EconomyApi.VAULT, crashAfterDeposit = true).apply { balances[alex] = BigDecimal("5") }
        val economy = VaultEconomy(EmptyCoroutineContext, listOf(legacy))

        val failure = assertInstanceOf(SculkFailure.OperationFailed::class.java, economy.transfer(alex, sam, BigDecimal("2")))

        assertTrue("nothing was refunded" in failure.describe(), failure.describe())
        assertTrue("$alex" in failure.describe() && "$sam" in failure.describe(), failure.describe())
        assertEquals(BigDecimal("3"), legacy.balances[alex])
        assertEquals(BigDecimal("2"), legacy.balances[sam])
    }

    @Test
    fun `a provider whose transfer throws at once is a failed operation and is not tried again in two halves`() = runTest {
        val unlocked = Ledger(EconomyApi.VAULT_UNLOCKED, transferring = { error("the provider was unregistered") }).apply {
            balances[alex] = BigDecimal("5")
        }
        val economy = VaultEconomy(EmptyCoroutineContext, listOf(unlocked))

        assertInstanceOf(SculkFailure.OperationFailed::class.java, economy.transfer(alex, sam, BigDecimal("2")))

        assertEquals(mapOf(alex to BigDecimal("5")), unlocked.balances)
    }

    @Test
    fun `a provider's asynchronous answer is awaited`() = runTest {
        val unlocked = Ledger(EconomyApi.VAULT_UNLOCKED, async = true).apply { balances[alex] = BigDecimal("7") }
        val economy = VaultEconomy(EmptyCoroutineContext, listOf(unlocked))
        assertEquals(BigDecimal("7"), economy.balance(alex).getOrThrow())
    }

    @Test
    fun `a provider that throws becomes a failed operation`() = runTest {
        val economy = VaultEconomy(EmptyCoroutineContext, listOf(Ledger(EconomyApi.VAULT, broken = true)))
        assertInstanceOf(SculkFailure.OperationFailed::class.java, economy.balance(alex))
    }

    @Test
    fun `creating an account reports whether it was new`() = runTest {
        val economy = VaultEconomy(EmptyCoroutineContext, listOf(Ledger(EconomyApi.VAULT)))
        assertTrue(economy.createAccount(alex, "Alex").getOrThrow())
        assertEquals(false, economy.createAccount(alex, "Alex").getOrThrow())
    }

    @Test
    fun `a legacy transfer whose caller's player leaves during the withdrawal still lands the money`() {
        val executor = FakeExecutor()
        val player = FakeEntity("Player Alex")
        val legacy = Ledger(EconomyApi.VAULT, whileWithdrawing = { executor.remove(player) }).apply {
            balances[alex] = BigDecimal("5")
        }
        executor.run {
            val economy = VaultEconomy(currentExecution().dispatcher(ExecutionContext.Global), listOf(legacy))
            launch { withEntity(player) { economy.transfer(alex, sam, BigDecimal("2")) } }.join()
        }
        assertEquals(BigDecimal("3"), legacy.balances[alex])
        assertEquals(BigDecimal("2"), legacy.balances[sam], "the deposit ran although the caller's player had left")
    }

    /** A backend over a map, standing in for a provider behind either API. */
    private class Ledger(
        override val api: EconomyApi,
        var registered: Boolean = true,
        private val async: Boolean = false,
        private val broken: Boolean = false,
        private val depositGate: CompletableFuture<Unit>? = null,
        private val whileWithdrawing: () -> Unit = {},
        private val crashAfterDeposit: Boolean = false,
        private val transferring: () -> Call<Outcome>? = { null },
    ) : EconomyBackend {
        var lastDeposit: CompletableFuture<Outcome>? = null

        val balances = HashMap<UUID, BigDecimal>()
        val refuseDepositsTo = HashSet<UUID>()
        var calls = 0

        override fun providerName(): String? = if (registered) "ledger-$api" else null

        override fun multiCurrency(): Boolean = api == EconomyApi.VAULT_UNLOCKED

        override fun currencies(): Call<List<String>> = call { listOf("coins") }

        override fun balance(account: UUID, currency: String?): Call<BigDecimal> = call { balances[account] ?: BigDecimal.ZERO }

        override fun has(account: UUID, amount: BigDecimal, currency: String?): Call<Boolean> = call {
            (balances[account] ?: BigDecimal.ZERO) >=
                amount
        }

        override fun deposit(account: UUID, amount: BigDecimal, currency: String?): Call<Outcome> {
            val work = {
                if (account in refuseDepositsTo) {
                    Outcome(false, null, "account frozen")
                } else {
                    Outcome(true, (balances[account] ?: BigDecimal.ZERO).add(amount).also { balances[account] = it }, null)
                        .also { if (crashAfterDeposit) error("the provider could not save") }
                }
            }
            val gate = depositGate ?: return call(work)
            return Call.Ready(gate.thenApply { work() }.also { lastDeposit = it })
        }

        override fun withdraw(account: UUID, amount: BigDecimal, currency: String?): Call<Outcome> = call {
            whileWithdrawing()
            val balance = balances[account] ?: BigDecimal.ZERO
            if (balance <
                amount
            ) {
                Outcome(false, balance, "insufficient funds")
            } else {
                Outcome(
                    true,
                    balance.subtract(amount).also {
                        balances[account] =
                            it
                    },
                    null,
                )
            }
        }

        override fun transfer(from: UUID, to: UUID, amount: BigDecimal, currency: String?): Call<Outcome>? = transferring()

        override fun createAccount(account: UUID, name: String): Call<Boolean> =
            call { if (account in balances) false else true.also { balances[account] = BigDecimal.ZERO } }

        override fun format(amount: BigDecimal, currency: String?): Call<String> = call { amount.toPlainString() }

        private fun <T> call(work: () -> T): Call<T> {
            calls++
            if (broken) return Call.Blocking { error("provider crashed") }
            return if (async) Call.Ready(CompletableFuture.completedFuture(work())) else Call.Blocking(work)
        }
    }
}
