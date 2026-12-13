---
title: Harden StateFlow/FakeReachability concurrency, JVM I/O polling, and module dependencies
change: patch
description: Serialize multi-StateFlow publishes and FakeReachability setters, move JVM interface polling onto Dispatchers.IO with fault tolerance, expose kotlinx-coroutines-core as api, and remove unused kotlinx-coroutines-android.
---

- **Concurrency (`StateFlowReachability`, `FakeReachability`):** Drain `publish()` updates through a single-writer loop outside `stateLock` so writes across `status`, `reachable`, and `dataMetered` stay ordered without holding a lock across inline `Dispatchers.Unconfined` collectors or `onClose()`. No new publish starts after `close()` (an already-in-progress write may still finish). `FakeReachability`'s `setReachable`/`setTransport`/`setDataMetered`/`emit` mutations use a matching single-writer drain so concurrent updates never diverge or lose edits.
- **JVM polling (`JvmReachability`, `Mapping.jvm`):** Run blocking `NetworkInterface` enumeration on `Dispatchers.IO`, survive transient non-cancellation exceptions inside the poll loop, ignore multicast addresses, and exclude `podman*`, `lxcbr*`, and `cni*` host-only bridges.
- **Dependencies & Apple metadata (`reachable/build.gradle.kts`, `AppleReachability`):** Promote `kotlinx-coroutines-core` to `api` (matching the public `StateFlow` return types), drop unused `kotlinx-coroutines-android` from `androidMain`, include JVM in the POM description, and align Apple's dispatch queue label to `com.happycodelucky.reachable.monitor`.
