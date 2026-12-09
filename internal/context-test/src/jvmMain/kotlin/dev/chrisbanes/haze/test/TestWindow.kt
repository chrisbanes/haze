// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.test

import java.awt.Frame
import java.awt.HeadlessException
import java.awt.Window

fun createTestWindow(title: String): Window {
  return try {
    Frame(title)
  } catch (_: HeadlessException) {
    // shortcut: java.awt.Window can't be constructed headless; replace with real Frames under Xvfb (follow-up to #2027)
    val unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply {
      isAccessible = true
    }
    val unsafe = unsafeField.get(null)
    val allocateMethod = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
    allocateMethod.invoke(unsafe, Window::class.java) as Window
  }
}
