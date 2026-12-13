/*
 * Reachable — Android `actual` for the singleton holder.
 *
 * Reads the process-wide application Context from `AppContext.context`
 * (captured before `Application.onCreate` by `AppContextInitializer` from
 * `com.happycodelucky.appcontext:appcontext`, or supplied manually via
 * `AppContext.install(context)` when `androidx.startup` is disabled) and
 * constructs an eagerly attached [AndroidReachability].
 */
package com.happycodelucky.reachable.internal

import com.happycodelucky.appcontext.AppContext
import com.happycodelucky.reachable.AndroidReachability
import com.happycodelucky.reachable.Reachability

internal actual fun createSharedReachability(): Reachability = AndroidReachability(AppContext.context)
