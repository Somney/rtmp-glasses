package com.meta.wearable.dat.externalsampleapps.cameraaccess.stream

internal data class InputWindow(val fps: Long, val kbps: Long, val bytes: Long, val ms: Long) {
  override fun toString() = "$fps fps · $kbps kbps · $bytes B / ${ms}ms"
}

// Compare elapsed media time with elapsed arrival time. The clocks have unrelated origins.
// This estimates growth since the fastest delivery, never absolute glass-to-screen latency.
internal class ArrivalClock {
  private var lastPts: Long? = null
  private var floor = Long.MAX_VALUE
  @Volatile var lag = 0L
    private set
  @Volatile var repeats = 0
    private set
  @Volatile var jumps = 0
    private set

  fun add(now: Long, ptsUs: Long) {
    lastPts?.let {
      if (ptsUs == it) repeats++
      if (ptsUs < it || ptsUs - it > 3_000_000L) {
        jumps++
        floor = Long.MAX_VALUE
      }
    }
    lastPts = ptsUs
    val offset = now - ptsUs / 1000
    floor = minOf(floor, offset)
    lag = offset - floor
  }
}

internal class SessionStats(private val fps: Int, private val high: Boolean) {
  private class Range {
    var n = 0
    var total = 0L
    var min = Long.MAX_VALUE
    var max = 0L
    fun add(value: Long) {
      n++
      total += value
      min = minOf(min, value)
      max = maxOf(max, value)
    }
    override fun toString() = if (n == 0) "–" else "$min / ${total / n} / $max"
  }

  private val rate = Range()
  private val input = Range()
  private val fresh = Range()
  private val waitTime = Range()
  private val drift = Range()
  private var slow = 0
  private var low = 0
  private var suspect = 0
  private var delayed = 0

  fun update(window: InputWindow, pictures: Long, output: Int, waitMs: Long,
             span: Long, target: Long, lag: Long, pictureAge: Long, congestion: Int): String {
    rate.add(window.kbps)
    input.add(window.fps)
    fresh.add(pictures)
    waitTime.add(waitMs)
    drift.add(lag)
    slow = if (window.fps * 4 < fps * 3) slow + 1 else 0
    low = if (high && window.kbps < 150) low + 1 else 0
    val possibleRepeat = output > 0 && pictures * 2 < output
    if (possibleRepeat) suspect++
    val backlog = maxOf(span, waitMs) > target + 750
    if (backlog) delayed++
    return when {
      congestion >= 80 -> "Send queue high ($congestion%)"
      backlog -> "Video queued · ${maxOf(span,waitMs)} ms"
      lag >= 1500 -> "Input lag · ${lag} ms"
      rate.n <= 3 -> "Warming up"
      pictureAge >= 750 -> "Stale picture · ${pictureAge} ms"
      possibleRepeat -> "Possible repeated frames"
      slow >= 3 -> "Low input FPS"
      low >= 4 -> "Low input bitrate"
      else -> "Monitoring"
    }
  }

  fun summary() = "Session · ${rate.n} samples · min / avg / max\n" +
      "Input kbps $rate · fps $input\nFresh fps $fresh · wait ms $waitTime\n" +
      "Arrival lag ms $drift · backlog $delayed · possible repeats $suspect samples"
}
