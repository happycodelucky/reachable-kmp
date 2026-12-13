---
title: Fix Android default-network handover bug, JVM poll validation, and handle idempotency
change: patch
description: Switch Android to registerDefaultNetworkCallback with active-network tracking, isolate vanishing JVM interfaces, reject non-positive JVM poll intervals, and make TestingOverrideHandle.uninstall() idempotent.
---

- **Android (`AndroidReachability`, `ReachabilityInitializer`):** Switch from `registerNetworkCallback(request, cb)` to `registerDefaultNetworkCallback(cb)` and track the active default network so Wi-Fi ↔ cellular handovers no longer falsely publish offline on stale `onLost` callbacks and background networks cannot overwrite the default path's transport or metering state. Guard nullable `applicationContext` and `ConnectivityManager` lookups and ensure `unregisterNetworkCallback` is called at most once even when `close()` races `attach()`.
- **JVM (`JvmReachability`):** Reject zero or negative `pollInterval` values with `IllegalArgumentException` (preventing a 100% CPU busy-spin) and isolate per-interface `NetworkInterface` snapshot failures in `systemNetworkInterfaces()` so a single vanishing interface does not discard healthy interfaces.
- **Testing hook (`TestingOverrideHandle`):** Make `uninstall()` idempotent via an atomic once-only latch so a second `uninstall()` cannot overwrite a subsequent test's override.
