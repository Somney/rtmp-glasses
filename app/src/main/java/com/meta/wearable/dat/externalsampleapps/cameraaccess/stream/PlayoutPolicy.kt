package com.meta.wearable.dat.externalsampleapps.cameraaccess.stream

/** All times are monotonic microseconds. Keep the selected delay as the steady-state floor. */
internal class PlayoutPolicy(private val base: Long, fps: Int) {
  private val interval = 1_000_000L / fps.coerceAtLeast(1)
  private var last = Long.MIN_VALUE
  @Volatile var target = base
    private set

  fun arrival(now: Long) {
    val previous = last
    last = now
    if (base == 0L || previous == Long.MIN_VALUE) return
    val gap = (now - previous).coerceAtLeast(0L)
    // A long gap can drain most of the buffer. Decay by 25 ms per second of calm.
    val extra = (gap - interval - base / 2).coerceIn(0L, 250_000L)
    target = maxOf(base + extra, target - gap / 40)
  }

  fun limitDue(now: Long, scheduled: Long): Long =
      if (base == 0L) now else minOf(scheduled, now + target + 250_000L)

  fun correction(margin: Long): Long {
    if (base == 0L) return 0L
    val error = target - margin
    val deadZone = maxOf(interval, target / 8)
    if (error in -deadZone..deadZone) return 0L
    // Normal drift stays gentle. Drain large backlogs faster without breaking HEVC references.
    val limit = if (error < -500_000L) interval / 4 else interval / 12
    return (error / 40).coerceIn(-limit, limit)
  }

  fun canResync(span: Long, audio: Boolean, data: ByteArray): Boolean {
    if (audio || base == 0L || span <= target + 1_000_000L) return false
    // Only skip directly to an independent picture carrying its own complete configuration.
    val types = HevcNals.split(data).map { it.type }
    return types.containsAll(listOf(32, 33, 34)) && types.any { it == 19 || it == 20 }
  }
}
