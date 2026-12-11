---
title: Harden StateFlow/FakeReachability concurrency, JVM I/O polling, and module dependencies
change: patch
description: Serialize multi-StateFlow publishes and FakeReachability setters, move JVM interface polling onto Dispatchers.IO with fault tolerance, expose kotlinx-coroutines-core as api, and remove unused kotlinx-coroutines-android.
---

- **Concurrency (`StateFlowReachability`, `FakeReachability`):** Serialize `publish()` writes across `status`, `reachable`, and `dataMetered` against the `closed` flip under a `SynchronizedObject` (keeping `onClose()` outside the lock), and serialize `FakeReachability`'s `setReachable`/`setTransport`/`setDataMetered`/`emit` mutations so concurrent updates never diverge or lose edits.
- **JVM polling (`JvmReachability`, `Mapping.jvm`):** Run blocking `NetworkInterface` enumeration on `Dispatchers.IO`, survive transient non-cancellation exceptions inside the poll loop, ignore multicast addresses, and exclude `podman*`, `lxcbr*`, and `cni*` host-only bridges.
- **Dependencies & Apple metadata (`reachable/build.gradle.kts`, `AppleReachability`):** Promote `kotlinx-coroutines-core` to `api` (matching the public `StateFlow` return types), drop unused `kotlinx-coroutines-android` from `androidMain`, include JVM in the POM description, and align Apple's dispatch queue label to `com.happycodelucky.reachable.monitor`.
