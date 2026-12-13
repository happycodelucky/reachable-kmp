package com.happycodelucky.reachable

import app.cash.turbine.test
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Host-JVM behavioral tests for [AndroidReachability] using the internal
 * [AndroidConnectivityAdapter] seam.
 */
class AndroidReachabilityTest {
    private val wifi = ReachabilityStatus(isReachable = true, transport = Transport.Wifi, isDataMetered = false)
    private val cellular = ReachabilityStatus(isReachable = true, transport = Transport.Cellular, isDataMetered = true)

    /** Value-equal stand-in mirroring Android's `Network`, which unparcels a new instance per callback. */
    private data class FakeNetwork(val id: String)

    private class FakeAdapter(private val returnRegistration: Boolean = true) : AndroidConnectivityAdapter {
        var attachCount: Int = 0
        var unregisterCount: Int = 0
        var listener: AndroidNetworkListener? = null
        var onAttach: (() -> Unit)? = null

        override fun attach(listener: AndroidNetworkListener): AndroidConnectivityRegistration? {
            attachCount++
            this.listener = listener
            onAttach?.invoke()
            return if (returnRegistration) {
                AndroidConnectivityRegistration { unregisterCount++ }
            } else {
                null
            }
        }
    }

    @Test
    fun deferredConstructStartsUnknownAndAttachIsIdempotent() {
        val reachability = AndroidReachability()
        assertEquals(ReachabilityStatus.Unknown, reachability.status.value)

        val adapter = FakeAdapter()
        reachability.attach(adapter)
        reachability.attach(adapter)

        assertEquals(1, adapter.attachCount)
        reachability.close()
        assertEquals(1, adapter.unregisterCount)
    }

    @Test
    fun attachAfterCloseIsNoOp() {
        val reachability = AndroidReachability()
        val adapter = FakeAdapter()

        reachability.close()
        reachability.attach(adapter)

        assertEquals(0, adapter.attachCount)
        assertEquals(0, adapter.unregisterCount)
    }

    @Test
    fun closeRacingAttachRollsBackRegistrationOnce() {
        val reachability = AndroidReachability()
        val adapter = FakeAdapter()
        adapter.onAttach = { reachability.close() }

        reachability.attach(adapter)

        assertEquals(1, adapter.attachCount)
        assertEquals(1, adapter.unregisterCount)

        // Subsequent close() does not unregister a second time.
        reachability.close()
        assertEquals(1, adapter.unregisterCount)
    }

    @Test
    fun nullConnectivityManagerDegradesGracefullyAndAllowsRetry() {
        val reachability = AndroidReachability()
        val failingAdapter = FakeAdapter(returnRegistration = false)

        reachability.attach(failingAdapter)

        assertEquals(1, failingAdapter.attachCount)
        assertEquals(ReachabilityStatus.Unknown, reachability.status.value)

        // A later attach with a working adapter succeeds because the failed attempt reset the latch.
        val workingAdapter = FakeAdapter(returnRegistration = true)
        reachability.attach(workingAdapter)
        assertEquals(1, workingAdapter.attachCount)

        requireNotNull(workingAdapter.listener).onCapabilitiesChanged(FakeNetwork("wifi"), wifi)
        assertEquals(wifi, reachability.status.value)

        reachability.close()
        assertEquals(0, failingAdapter.unregisterCount)
        assertEquals(1, workingAdapter.unregisterCount)
    }

    @Test
    fun onLostMatchesActiveNetworkByValueAcrossDistinctInstances() =
        runTest {
            val reachability = AndroidReachability()
            val adapter = FakeAdapter()
            reachability.attach(adapter)
            val listener = requireNotNull(adapter.listener)

            reachability.status.test {
                assertEquals(ReachabilityStatus.Unknown, awaitItem())

                // Store FakeNetwork("wifi") on capabilities changed, then deliver a *distinct*
                // but value-equal FakeNetwork("wifi") to onLost (as Android's Parcelable Network does).
                listener.onCapabilitiesChanged(FakeNetwork("wifi"), wifi)
                assertEquals(wifi, awaitItem())

                // A non-matching network loss is ignored.
                listener.onLost(FakeNetwork("cellular"))
                expectNoEvents()
                assertTrue(reachability.isReachable)

                // A distinct instance with the same value clears the active network and publishes Unknown.
                listener.onLost(FakeNetwork("wifi"))
                assertEquals(ReachabilityStatus.Unknown, awaitItem())
                assertFalse(reachability.isReachable)
            }

            reachability.close()
        }

    @Test
    fun handoverIgnoresStaleOnLostForPreviousNetwork() =
        runTest {
            val reachability = AndroidReachability()
            val adapter = FakeAdapter()
            reachability.attach(adapter)
            val listener = requireNotNull(adapter.listener)

            val wifiNet = Any()
            val cellNet = Any()

            reachability.status.test {
                assertEquals(ReachabilityStatus.Unknown, awaitItem())

                listener.onCapabilitiesChanged(wifiNet, wifi)
                assertEquals(wifi, awaitItem())

                // Default network hands over to cellular, then stale onLost arrives for wifiNet.
                listener.onAvailable(cellNet)
                listener.onCapabilitiesChanged(cellNet, cellular)
                assertEquals(cellular, awaitItem())

                listener.onLost(wifiNet)
                expectNoEvents()
                assertTrue(reachability.isReachable)
                assertEquals(cellular, reachability.status.value)

                // Losing the active default network does transition to offline.
                listener.onLost(cellNet)
                assertEquals(ReachabilityStatus.Unknown, awaitItem())
                assertFalse(reachability.isReachable)
            }

            reachability.close()
        }

    @Test
    fun staleOnLostBetweenOnAvailableAndOnCapabilitiesChangedDoesNotFlashOffline() =
        runTest {
            val reachability = AndroidReachability()
            val adapter = FakeAdapter()
            reachability.attach(adapter)
            val listener = requireNotNull(adapter.listener)

            val wifiNet = Any()
            val cellNet = Any()

            reachability.status.test {
                assertEquals(ReachabilityStatus.Unknown, awaitItem())

                listener.onCapabilitiesChanged(wifiNet, wifi)
                assertEquals(wifi, awaitItem())

                listener.onAvailable(cellNet)
                listener.onLost(wifiNet)
                expectNoEvents()
                assertTrue(reachability.isReachable)

                listener.onCapabilitiesChanged(cellNet, cellular)
                assertEquals(cellular, awaitItem())
            }

            reachability.close()
        }

    @Test
    fun onUnavailablePublishesUnknown() =
        runTest {
            val reachability = AndroidReachability()
            val adapter = FakeAdapter()
            reachability.attach(adapter)
            val listener = requireNotNull(adapter.listener)

            val wifiNet = Any()
            listener.onCapabilitiesChanged(wifiNet, wifi)
            assertTrue(reachability.isReachable)

            listener.onUnavailable()
            assertEquals(ReachabilityStatus.Unknown, reachability.status.value)
            assertFalse(reachability.isReachable)

            reachability.close()
        }
}
