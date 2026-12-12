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
 * Both the explicit `Reachability(context)` factory and the `Reachability.shared`
 * singleton (which reads `AppContext.context`) construct an immediately-attached
 * `AndroidReachability(context)`.
 *
 * Min-SDK 30 (CLAUDE.md §1, gradle/libs.versions.toml). `NetworkCallback`,
 * `registerDefaultNetworkCallback`, `NET_CAPABILITY_VALIDATED`, and the
 * `getSystemService(Class)` overload are all available on API 24+, so no
 * version checks are needed.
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
 * Immediately resolves [ConnectivityManager], seeds [status] from the active
 * network, and registers the default-network callback on construction.
 *
 * Permission: requires `android.permission.ACCESS_NETWORK_STATE`. Declared
 * in the library's `AndroidManifest.xml` so it merges into consumer apps;
 * no runtime grant needed (it's a normal-protection permission).
 */
internal class AndroidReachability internal constructor(adapter: AndroidConnectivityAdapter) : StateFlowReachability() {
    /** Active registration handle; consumed once via `getAndSet(null)` on close. */
    private val registrationRef = atomic<AndroidConnectivityRegistration?>(null)

    /**
     * Most recently observed default-network identity, used to ignore stale
     * `onLost(oldNetwork)` callbacks that arrive after handover to a new default network.
     */
    private val activeNetworkRef = atomic<Any?>(null)

    /**
     * Production path used by `Reachability(context)` and `Reachability.shared`:
     * attaches immediately via [ConnectivityManagerAdapter].
     *
     * @param context Any [Context]. Upgraded to `applicationContext` (falling back
     *   to [context] if `applicationContext` is null in synthetic wrappers).
     */
    internal constructor(context: Context) : this(ConnectivityManagerAdapter(context))

    init {
        val registration = adapter.attach(makeListener())
        if (registration != null) {
            registrationRef.value = registration
            if (isClosed && registrationRef.compareAndSet(registration, null)) {
                registration.unregister()
            }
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
