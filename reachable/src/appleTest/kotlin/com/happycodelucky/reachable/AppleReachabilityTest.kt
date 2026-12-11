package com.happycodelucky.reachable

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Native smoke tests for [AppleReachability] via the public `Reachability()`
 * factory on macOS arm64 and iOS Simulator arm64.
 */
class AppleReachabilityTest {
    @Test
    fun publicFactoryConstructsReadsAndClosesIdempotently() {
        val reachability = Reachability()
        reachability.use { current ->
            val snapshot = current.status.value
            assertEquals(snapshot.isReachable, current.isReachable)
            assertEquals(snapshot.isDataMetered, current.isDataMetered)
        }
        // Idempotent second close must not throw.
        reachability.close()
    }
}
