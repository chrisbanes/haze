// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.test

import java.util.concurrent.CancellationException
import kotlin.random.Random

/** A failed invariant in the initial state (step -1), a transition, or final teardown. */
class LifecycleTraceFailure(val step: Int, val invariant: String, val cause: Throwable)

fun <Operation> seededLifecycleTraces(
  operations: List<Operation>,
  firstSeed: Int,
  replay: (List<Operation>) -> LifecycleTraceFailure?,
) {
  fun run(sequence: List<Operation>): LifecycleTraceFailure? = try {
    replay(sequence)
  } catch (failure: Exception) {
    if (failure is CancellationException) throw failure
    LifecycleTraceFailure(sequence.lastIndex, "${failure.javaClass.name} at ${failure.stackTrace.firstOrNull()}", failure)
  }

  repeat(64) { index ->
    val seed = firstSeed + index
    val random = Random(seed)
    val sequence = List(random.nextInt(50, 81)) { operations.random(random) }
    val failure = run(sequence) ?: return@repeat
    var trace = sequence.take(failure.step + 1)
    var position = 0
    while (position < trace.size) {
      val shorter = trace.filterIndexed { index, _ -> index != position }
      val reproduced = run(shorter)
      if (reproduced?.invariant == failure.invariant) {
        trace = shorter.take(reproduced.step + 1)
        position = 0
      } else {
        position++
      }
    }
    val minimized = run(trace)
    throw AssertionError("seed=$seed, minimal trace=$trace, invariant=${failure.invariant}", minimized?.cause ?: failure.cause)
  }
}

class LifecycleInvariantFailure(name: String, cause: AssertionError) : AssertionError(name, cause)

inline fun verifyLifecycleInvariant(name: String, assertion: () -> Unit) {
  try {
    assertion()
  } catch (failure: AssertionError) {
    throw LifecycleInvariantFailure(name, failure)
  }
}
