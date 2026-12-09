// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.test

/**
 * Compose exposes registration and disposal but no way to inspect retained observers. A detached
 * owner can suppress callbacks while its observer is still registered, and a GC check would depend
 * on timing. Copy the list under Compose's own snapshot lock.
 */
fun registeredSnapshotApplyObservers(): List<*> {
  val snapshotClass = Class.forName("androidx.compose.runtime.snapshots.SnapshotKt")
  val lock = snapshotClass.getDeclaredField("lock").apply { isAccessible = true }.get(null)
  val observers = snapshotClass.getDeclaredField("applyObservers").apply { isAccessible = true }
  return synchronized(checkNotNull(lock)) { (observers.get(null) as List<*>).toList() }
}
