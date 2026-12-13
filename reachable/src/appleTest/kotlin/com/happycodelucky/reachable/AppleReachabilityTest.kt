package com.happycodelucky.reachable

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Native smoke tests for [AppleReachability] via the public `Reachability()`
 * factory on macOS arm64 and iOS Simulator arm64.
 */
class AppleReachabilityTest {
    @Test
    fun publicFactoryConstructsReadsAndClosesIdempotently() {
        val reachability = Reachability()
        reachability.use { current ->
            // Assert against a single snapshot: status.value and isReachable are separate
            // StateFlows, so comparing them back-to-back right after construction would race
            // nw_path_monitor's initial asynchronous path delivery.
            val snapshot = current.status.value
            if (snapshot.isReachable) {
                assertNotEquals(Transport.None, snapshot.transport)
            } else {
                assertEquals(Transport.None, snapshot.transport)
            }
        }
        // Idempotent second close must not throw.
        reachability.close()
    }
}
