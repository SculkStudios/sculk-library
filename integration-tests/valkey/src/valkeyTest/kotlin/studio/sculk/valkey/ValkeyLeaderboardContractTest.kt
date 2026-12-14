package studio.sculk.valkey

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.leaderboard.LeaderboardStore
import studio.sculk.leaderboard.LeaderboardStoreContract
import studio.sculk.leaderboard.valkey.valkey
import java.util.concurrent.atomic.AtomicInteger

/**
 * The Valkey leaderboard store passes the contract every backend passes, against a real Valkey; it refuses
 * boards that rank ties by time, which the contract checks. Each test has a key prefix of its own.
 */
class ValkeyLeaderboardContractTest : LeaderboardStoreContract() {
    private val prefix = "leaderboard-contract-${System.nanoTime()}-${tests.incrementAndGet()}"

    override suspend fun store(): LeaderboardStore = LeaderboardStore.valkey(scope, valkey, prefix).getOrThrow()

    companion object {
        private val tests = AtomicInteger()
        private lateinit var owner: SculkScope
        private lateinit var valkey: ValkeyConnection

        @JvmStatic
        @BeforeAll
        fun connect() {
            Valkey.connection().let { (scope, connection) ->
                owner = scope
                valkey = connection
            }
        }

        @JvmStatic
        @AfterAll
        fun disconnect() {
            owner.close()
        }
    }
}
