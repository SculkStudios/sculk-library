@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.games

import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.delayTicks
import studio.sculk.itest.harness.Scenarios
import studio.sculk.paper.SculkPaperPlugin
import java.io.File

/**
 * Plays games on real servers with real clients as the players: arenas copied from a template, players saved
 * and restored, kits, rejoining, queues, the sweep of leftovers and a closing scope. Writes `results.properties`
 * and stops the server.
 */
class GamesCheckPlugin : SculkPaperPlugin() {
    private val results = Scenarios(passDetail = true)

    override suspend fun start() {
        sculk.scope.launch {
            delayTicks(20)
            val file = File(dataFolder, "results.properties")
            val suite = Suite(sculk, server, dataFolder.toPath(), results)
            var handedOver = false
            try {
                suite.keepOwnHealth()
                suite.prepareTemplate()
                suite.connectGuests()
                suite.copiedArena()
                suite.sweptLeftovers()
                suite.savedAndRestored()
                suite.kitForThoseStaying()
                suite.rejoinedWithinTime()
                suite.returnedAfterTheGame()
                suite.queuedUntilTheArenaIsBack()
                suite.gamesAskingEachOther()
                suite.askedInOrder()
                handedOver = suite.closeWithTheScope(file)
            } catch (failure: Exception) {
                results["setup"] = "FAIL: ${failure::class.simpleName}: ${failure.message}"
            } finally {
                if (!handedOver) {
                    suite.disconnectGuests()
                    results.write(file)
                    server.shutdown()
                }
            }
        }
    }
}
