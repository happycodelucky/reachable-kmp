---
title: Adopt appcontext for Reachability.shared on Android
change: minor
description: Replace ReachabilityInitializer with com.happycodelucky.appcontext:appcontext for Android singleton initialization
---

`Reachability.shared` on Android now reads the process-wide application `Context` from `com.happycodelucky.appcontext:appcontext` (`AppContext.context`) instead of shipping its own `androidx.startup` `ReachabilityInitializer`.

- **Single shared startup initializer:** Downstream apps using multiple libraries no longer register a separate `androidx.startup.Initializer` per library.
- **Explicit factory preserved:** `Reachability(context: Context)` remains available unchanged for callers that want an explicit-lifecycle instance with a custom `Context`.
- **Disabled `InitializationProvider`:** Apps that disable `androidx.startup` can call `AppContext.install(applicationContext)` once in `Application.onCreate()` before reading `Reachability.shared`, or use `Reachability(context)`.
