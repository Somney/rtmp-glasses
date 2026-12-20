// FramePacer - jitter buffer for the bursty glasses video
//
// Frames from the glasses arrive in clumps: nothing for a moment, then several at once. Sent on
// as-is, that becomes stutter followed by a "fast-forward" burst. The pacer holds frames for a
// target delay and releases them evenly, on the schedule of their capture timestamps.
//
// PlayoutPolicy adjusts the target after gaps and corrects drift using queued media time.
//
// [scheduleShiftUs] reports how far the schedule has moved from its starting point, so audio can
// be delayed by the same amount and stay in sync.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.stream

import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport

class FramePacer(
    private val name: String,
    private val onGap: (Boolean) -> Unit = {},
    private val sink: (data: ByteArray, presentationTimeUs: Long, isCodecConfig: Boolean) -> Unit,
) {
  private class Item(val data: ByteArray, val ptsUs: Long, val isConfig: Boolean, val epoch: Long, val arrival: Long)

  companion object {
    private const val TAG = "GlassesLive:Pacer"
    private const val CAPACITY = 400
    private const val LATE_TOLERANCE_US = 30_000L
    // Timestamp jumps bigger than this (glasses restarted the stream) re-anchor everything.
    private const val MAX_PTS_GAP_US = 3_000_000L
  }

  /** Target buffering in microseconds. 0 = pass frames through immediately. */
  @Volatile var delayUs: Long = 0L

  /** Schedule movement since start (µs, positive = video playing later than originally). */
  @Volatile var scheduleShiftUs: Long = 0L
    private set

  /** Total frames released; the UI samples it for the "out" fps. */
  @Volatile var emittedFrames: Long = 0L
    private set

  @Volatile private var policy = PlayoutPolicy(0, 30)
  private var audio = false
  val targetMs get() = policy.target / 1000
  val spanMs get() = queue.peek()?.let { head ->
    val end = newestPtsUs
    if (head.isConfig || end <= head.ptsUs) 0L else (end - head.ptsUs) / 1000
  } ?: 0L
  @Volatile var residenceMs = 0L
    private set
  @Volatile var resyncs = 0L
    private set
  val depth: Int get() = queue.size
  @Volatile var dropped = 0L
    private set
  @Volatile private var epoch = 0L
  private var deliveredEpoch = 0L
  @Volatile private var cameraEpoch = -1L

  @Synchronized fun resetCamera() {
    cameraEpoch = ++epoch
    dropped += queue.size
    queue.clear()
    newestPtsUs = Long.MIN_VALUE
    reanchor = true
    thread?.let { LockSupport.unpark(it) }
  }

  private val queue = LinkedBlockingQueue<Item>(CAPACITY)
  @Volatile private var newestPtsUs = Long.MIN_VALUE
  @Volatile private var running = false
  @Volatile private var thread: Thread? = null

  // Schedule: frame with pts P is due at clock (P + offsetUs).
  private var offsetUs = 0L
  private var initialOffsetUs = 0L
  private var anchored = false
  @Volatile private var reanchor = false
  private var lastPtsUs = Long.MIN_VALUE

  fun start(fps: Int, hasAudio: Boolean) {
    if (running) return
    policy = PlayoutPolicy(delayUs, fps)
    audio = hasAudio
    residenceMs = 0L
    resyncs = 0L
    dropped = 0L
    deliveredEpoch = epoch
    reanchor = false
    anchored = false
    lastPtsUs = Long.MIN_VALUE
    newestPtsUs = Long.MIN_VALUE
    scheduleShiftUs = 0L
    emittedFrames = 0L
    thread =
        Thread({ loop() }, "FramePacer-$name").apply {
          priority = Thread.MAX_PRIORITY
        }
    running = true
    thread?.start()
  }

  fun stop() {
    running = false
    thread?.interrupt()
    thread = null
    queue.clear()
  }

  @Synchronized fun offer(data: ByteArray, presentationTimeUs: Long, isCodecConfig: Boolean) {
    if (!running) return
    val arrival = nowUs()
    if (!isCodecConfig) {
      policy.arrival(arrival)
      val head = queue.peek()
      if (head != null && !head.isConfig &&
          policy.canResync(presentationTimeUs - head.ptsUs, audio, data)) {
        resyncs++
        discardBacklog()
      }
      newestPtsUs = presentationTimeUs
    }
    if (!queue.offer(Item(data, presentationTimeUs, isCodecConfig, epoch, arrival))) {
      // Far more than the buffer can hold: the consumer is stuck. Start fresh.
      Log.w(TAG, "Pacer overflow, dropping ${queue.size} frames")
      discardBacklog()
      queue.offer(Item(data, presentationTimeUs, isCodecConfig, epoch, arrival))
    }
  }

  private fun discardBacklog() {
    epoch++
    dropped += queue.size
    queue.clear()
    reanchor = true
    thread?.let { LockSupport.unpark(it) }
  }

  private fun nowUs(): Long = System.nanoTime() / 1000

  private fun loop() {
    while (running && Thread.currentThread() === thread) {
      val item =
          try {
            queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
          } catch (_: InterruptedException) {
            break
          }
      if (item.epoch != epoch) continue
      val delay = policy.target
      if (delay <= 0L || item.isConfig) {
        emit(item)
        continue
      }

      val now = nowUs()
      val jumped =
          lastPtsUs != Long.MIN_VALUE &&
              (item.ptsUs < lastPtsUs || item.ptsUs - lastPtsUs > MAX_PTS_GAP_US)
      if (!anchored || jumped || reanchor) {
        // First frame, glasses restarted, or overflow: schedule it one full buffer from now.
        offsetUs = now + delay - item.ptsUs
        // Keep the reported shift continuous (only the very first anchor defines zero).
        initialOffsetUs = if (!anchored) offsetUs else offsetUs - scheduleShiftUs
        anchored = true
        reanchor = false
      }
      lastPtsUs = item.ptsUs

      // A forward timestamp discontinuity used to park the consumer for up to 3 s.
      // Limit the wait to the target plus a short allowance for an early batch.
      val dueLimit = now + delay + 250_000L
      var due = minOf(item.ptsUs + offsetUs, dueLimit)
      offsetUs = due - item.ptsUs
      val slack = due - now
      if (slack < -LATE_TOLERANCE_US) {
        // Stall longer than the buffer: show this frame now and continue from here.
        offsetUs = now - item.ptsUs
        due = now
      } else {
        val newest = newestPtsUs
        val queued = if (newest != Long.MIN_VALUE) maxOf(0L, newest - item.ptsUs) else 0L
        val margin = slack + queued
        val step = policy.correction(margin)
        offsetUs += step
        due += step
      }
      scheduleShiftUs = offsetUs - initialOffsetUs

      var wait = due - nowUs()
      while (wait > 0 && running && item.epoch == epoch && Thread.currentThread() === thread) {
        LockSupport.parkNanos(wait * 1000)
        wait = due - nowUs()
      }
      if (!running) break
      emit(item)
    }
  }

  private fun emit(item: Item) {
    try {
      if (item.epoch != epoch || Thread.currentThread() !== thread) return
      if (deliveredEpoch != item.epoch) {
        onGap(cameraEpoch > deliveredEpoch)
        deliveredEpoch = item.epoch
      }
      if (!item.isConfig) residenceMs = (nowUs() - item.arrival) / 1000
      sink(item.data, item.ptsUs, item.isConfig)
      if (!item.isConfig) emittedFrames++
    } catch (e: Exception) {
      Log.e(TAG, "Sink failed", e)
    }
  }
}
