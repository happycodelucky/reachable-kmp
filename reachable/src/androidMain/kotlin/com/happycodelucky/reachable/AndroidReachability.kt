/*
 * Reachable — Android implementation.
 *
 * Wraps `ConnectivityManager.registerDefaultNetworkCallback` so only the
 * system's active default network is observed. Using the default-network
 * callback (available since API 24; our minSdk is 30) avoids two classic
 * multi-network bugs of `registerNetworkCallback(request, cb)`:
 *
 *   1. During a Wi-Fi ↔ cellular handover, losing the previous network does
 *      not falsely publish offline while the surviving default network is up.
 *   2. Non-default background networks cannot overwrite the default path's
 *      transport or metering state.
 *
 * Validation still enforces both `NET_CAPABILITY_INTERNET` and
 * `NET_CAPABILITY_VALIDATED` via [mapAndroidCapabilities], so captive portals
 * and DNS blackholes report `isReachable = false`.
 *
 * The class supports two construction paths:
 *
 *   1. `AndroidReachability(context)` — used by the public
 *      `Reachability(context)` factory. Attaches immediately.
 *   2. `AndroidReachability()` — the deferred path used by
 *      [com.happycodelucky.reachable.Reachability.shared]. Returns an
 *      instance whose `status.value == ReachabilityStatus.Unknown` until
 *      [attach] is called (typically by [ReachabilityInitializer]).
 */

// `StateFlowReachability` is `@TestingOnly` to keep its constructor out of
// production consumer reach — but `:reachable`'s own platform subclasses are
// the original consumers. Opt in at the file level so the inheritance is
// allowed; the opt-in does not leak (`AndroidReachability` itself is `internal`).
@file:OptIn(TestingOnly::class)

package com.happycodelucky.reachable

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.happycodelucky.reachable.internal.StateFlowReachability
import com.happycodelucky.reachable.internal.mapAndroidCapabilities
import kotlinx.atomicfu.atomic

/** Teardown handle returned by [AndroidConnectivityAdapter.attach]. */
internal fun interface AndroidConnectivityRegistration {
    fun unregister()
}

/** Narrow, Android-SDK-free callback seam so `AndroidReachability` is unit-testable on host JVM. */
internal interface AndroidNetworkListener {
    fun onAvailable(network: Any)

    fun onCapabilitiesChanged(network: Any, status: ReachabilityStatus)

    fun onLost(network: Any)

    fun onUnavailable()
}

/** Platform registration seam; production uses [ConnectivityManagerAdapter]. */
internal fun interface AndroidConnectivityAdapter {
    fun attach(listener: AndroidNetworkListener): AndroidConnectivityRegistration?
}

/**
 * Android-side `Reachability` over `ConnectivityManager.registerDefaultNetworkCallback`.
 *
 * **Lifecycle in two phases.** Constructor is completely side-effect-free with
 * respect to Android framework APIs; registration happens in [attach].
 *
 * Permission: requires `android.permission.ACCESS_NETWORK_STATE`. Declared
 * in the library's `AndroidManifest.xml` so it merges into consumer apps.
 */
internal class AndroidReachability internal constructor() : StateFlowReachability() {
    /** Single-shot attach latch (CLAUDE.md §3 — atomicfu, no volatile). */
    private val attached = atomic(false)

    /** Active registration handle; consumed once via `getAndSet(null)` on close/rollback. */
    private val registrationRef = atomic<AndroidConnectivityRegistration?>(null)

    /**
     * Most recently observed default-network identity, used to ignore stale
     * `onLost(oldNetwork)` callbacks that arrive after handover to a new default network.
     */
    private val activeNetworkRef = atomic<Any?>(null)

    /**
     * Explicit-lifecycle path used by `Reachability(context)`: attaches immediately.
     *
     * @param context Any [Context]. Upgraded to `applicationContext` (falling back
     *   to [context] if `applicationContext` is null in synthetic wrappers).
     */
    internal constructor(context: Context) : this() {
        attach(context)
    }

    /**
     * Resolve [ConnectivityManager], seed [status] from the active network,
     * and register the default-network callback. Idempotent and no-op after [close].
     */
    internal fun attach(context: Context) {
        attach(ConnectivityManagerAdapter(context))
    }

    /** Testable attach entrypoint accepting an [AndroidConnectivityAdapter]. */
    internal fun attach(adapter: AndroidConnectivityAdapter) {
        if (isClosed || !attached.compareAndSet(expect = false, update = true)) return

        val registration = adapter.attach(makeListener())
        if (registration == null) {
            // Allow a later attach() (e.g. with a real application Context) to retry.
            attached.value = false
            return
        }
        registrationRef.value = registration

        // close() may have completed between the isClosed check above and
        // registration — onClose() saw a null ref and had nothing to tear down,
        // so roll the registration back here (consuming it atomically so
        // unregister() runs at most once).
        if (isClosed && registrationRef.compareAndSet(registration, null)) {
            registration.unregister()
        }
    }

    override fun onClose() {
        registrationRef.getAndSet(null)?.unregister()
    }

    private fun makeListener(): AndroidNetworkListener =
        object : AndroidNetworkListener {
            override fun onAvailable(network: Any) {
                activeNetworkRef.value = network
            }

            override fun onCapabilitiesChanged(network: Any, status: ReachabilityStatus) {
                activeNetworkRef.value = network
                publish(status)
            }

            override fun onLost(network: Any) {
                // Compare by value (not reference identity): Android unparcels a fresh
                // `Network` instance for every callback invocation, so `network` is
                // equal to — not identical to — the `Network` stored earlier.
                while (true) {
                    val current = activeNetworkRef.value
                    if (current != null && current != network) return
                    if (activeNetworkRef.compareAndSet(expect = current, update = null)) {
                        publish(ReachabilityStatus.Unknown)
                        return
                    }
                }
            }

            override fun onUnavailable() {
                activeNetworkRef.value = null
                publish(ReachabilityStatus.Unknown)
            }
        }
}

private class ConnectivityManagerAdapter(private val context: Context) : AndroidConnectivityAdapter {
    override fun attach(listener: AndroidNetworkListener): AndroidConnectivityRegistration? {
        val appContext = context.applicationContext ?: context
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return null

        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    listener.onAvailable(network)
                }

                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    listener.onCapabilitiesChanged(network, toStatus(capabilities))
                }

                override fun onLost(network: Network) {
                    listener.onLost(network)
                }

                override fun onUnavailable() {
                    listener.onUnavailable()
                }
            }

        seedFromActiveNetwork(cm, listener)
        cm.registerDefaultNetworkCallback(callback)
        return AndroidConnectivityRegistration {
            runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }

    private fun seedFromActiveNetwork(cm: ConnectivityManager, listener: AndroidNetworkListener) {
        val active = cm.activeNetwork ?: return
        val caps = cm.getNetworkCapabilities(active) ?: return
        listener.onCapabilitiesChanged(active, toStatus(caps))
    }

    private fun toStatus(caps: NetworkCapabilities): ReachabilityStatus {
        val temporarilyNotMetered =
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED)
        return mapAndroidCapabilities(
            hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            hasValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            hasWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            hasEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
            hasCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            notMetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
            temporarilyNotMetered = temporarilyNotMetered,
        )
    }
}
