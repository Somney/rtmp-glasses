package com.meta.wearable.dat.externalsampleapps.cameraaccess.stream

import java.util.concurrent.atomic.AtomicLong

internal class StreamHealth {
  val pictures = AtomicLong()
  val faults = AtomicLong()
  @Volatile var lastPicture = 0L
  @Volatile var lastInput = 0L
  @Volatile var lastOutput = 0L
  @Volatile var longestGap = 0L

  private var bytes = 0L
  private var frames = 0L
  private var windowStart = 0L

  @Synchronized fun sample(now: Long): String {
    val elapsed = (now - windowStart).coerceAtLeast(1)
    val result = "${frames * 1000 / elapsed} fps · ${bytes * 8 / elapsed} kbps · $bytes B / ${elapsed}ms"
    windowStart = now
    frames = 0
    bytes = 0
    return result
  }

  @Synchronized fun input(now: Long, size: Int = 0, config: Boolean = false) {
    bytes += size
    if (config) return
    frames++
    val prev = lastInput
    if (prev > 0) longestGap = maxOf(longestGap, now - prev)
    lastInput = now
  }

  fun picture(now: Long) {
    lastPicture = now
    pictures.incrementAndGet()
  }

  @Synchronized fun reset(now: Long) {
    windowStart = now
    frames = 0
    bytes = 0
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
