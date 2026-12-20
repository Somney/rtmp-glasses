package com.meta.wearable.dat.externalsampleapps.cameraaccess.stream

import java.util.concurrent.atomic.AtomicLong

internal class StreamHealth {
  val pictures = AtomicLong()
  val faults = AtomicLong()
  @Volatile var lastPicture = 0L
  @Volatile var lastInput = 0L
  @Volatile var lastOutput = 0L
  @Volatile var longestGap = 0L

  fun input(now: Long) {
    val prev = lastInput
    if (prev > 0) longestGap = maxOf(longestGap, now - prev)
    lastInput = now
  }

  fun picture(now: Long) {
    lastPicture = now
    pictures.incrementAndGet()
  }

  fun reset(now: Long) {
    pictures.set(0)
    faults.set(0)
    lastPicture = now
    lastInput = now
    lastOutput = now
    longestGap = 0
  }

  fun status(now: Long, bufferMs: Int, decoding: Boolean): String = when {
    now - lastInput >= 1500 -> "No input · ${(now - lastInput) / 1000}s"
    now - lastPicture >= bufferMs + 3000L ->
      if (decoding) "Decoder stalled" else "Waiting for video"
    now - lastOutput >= bufferMs + 4000L -> "No output FPS update"
    else -> "Monitoring"
  }
}
