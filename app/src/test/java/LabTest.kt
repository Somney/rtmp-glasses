package com.meta.wearable.dat.externalsampleapps.cameraaccess.stream

import org.junit.Test

class LabTest {
  private fun nal(type: Int, marker: Int = 9) = byteArrayOf(0,0,0,1,(type*2).toByte(),1,marker.toByte())
  private val headers = nal(32) + nal(33) + nal(34)

  @Test fun multipleSlicesAndHeadersAreSentOnce() {
    val pic = nal(19) + nal(19, 8)
    val calls = mutableListOf<ByteArray>()
    HevcGate().accept(headers + pic) { bytes, key, config ->
      check(key != config)
      calls.add(bytes)
    }
    check(calls.size == 2)
    check(calls[0].contentEquals(headers))
    check(calls[1].contentEquals(pic))
  }

  @Test fun recoveryRequiresKeyAndCompleteHeaders() {
    val gate = HevcGate()
    var calls = 0
    fun send(data: ByteArray) = gate.accept(data) { _, _, _ -> calls++ }
    send(nal(32))
    send(nal(33))
    send(nal(19))
    check(calls == 0)
    send(nal(34))
    send(nal(19))
    send(nal(1))
    check(calls == 3)
    gate.discontinuity()
    send(nal(1))
    check(calls == 3)
    send(nal(20))
    check(calls == 5)
    gate.discontinuity(true)
    send(nal(20))
    check(calls == 5)
    send(headers)
    send(nal(19))
    check(calls == 7)
  }

  @Test fun repeatedOutputDoesNotMaskMissingVideo() {
    val h = StreamHealth()
    h.reset(100)
    h.lastOutput = 6000
    check(h.status(6000, 1000, true).startsWith("No input"))
    h.input(6000)
    check(h.status(6000, 1000, true) == "Decoder stalled")
    h.picture(6000)
    check(h.status(6000, 1000, true) == "Monitoring")
    check(h.longestGap == 5900L)
    h.input(12000)
    h.picture(12000)
    check(h.status(12000, 1000, false) == "No output FPS update")
  }

  @Test fun inputWindowsCountBytesAndExcludeConfigFromFps() {
    val health = StreamHealth()
    health.reset(100)
    health.input(110, 100, true)
    check(health.lastInput == 100L)
    repeat(25) { health.input(120, 996) }
    check(health.sample(1100) == "25 fps · 200 kbps · 25000 B / 1000ms")
    check(health.sample(2100) == "0 fps · 0 kbps · 0 B / 1000ms")
    health.input(2200, 1000)
    health.reset(2300)
    check(health.sample(2800).startsWith("0 fps · 0 kbps"))
  }

  @Test fun adaptiveTargetCapsAndDecays() {
    val p = PlayoutPolicy(500_000, 30)
    p.arrival(0)
    p.arrival(668_000)
    check(p.target == 750_000L)
    repeat(300) { p.arrival(668_000L + (it + 1) * 40_000L) }
    check(p.target == 500_000L)
    check(p.correction(p.target) == 0L)
    check(p.correction(0) in 1L..2778L)
    check(p.correction(6_000_000) in -8333L..-8000L)
    val off = PlayoutPolicy(0, 30)
    off.arrival(0)
    off.arrival(900_000)
    check(off.target == 0L && off.correction(900_000) == 0L)
  }

  @Test fun backlogSkipsOnlyAtSelfContainedVideoOnlyIdr() {
    val p = PlayoutPolicy(500_000, 30)
    val key = headers + nal(19)
    check(!p.canResync(900_000, false, key))
    check(!p.canResync(2_000_000, true, key))
    check(!p.canResync(2_000_000, false, nal(19)))
    check(!p.canResync(2_000_000, false, headers + nal(1)))
    check(p.canResync(2_000_000, false, key))
  }

  @Test fun arrivalClockHandlesBurstsAndCameraRestarts() {
    val clock = ArrivalClock()
    clock.add(100, 8_000_000)
    clock.add(2100, 8_100_000)
    check(clock.lag == 1900L)
    clock.add(2100, 8_100_000)
    check(clock.repeats == 1)
    clock.add(2110, 10_010_000)
    check(clock.lag == 0L)
    clock.add(2200, 100)
    check(clock.jumps == 1 && clock.lag == 0L)
    clock.add(3200, 5_000_000)
    check(clock.jumps == 2 && clock.lag == 0L)
  }

  @Test fun reportKeepsOldPeaksAndFlagsRepeatedOutput() {
    val stats = SessionStats(30, true)
    fun add(rate: Long, fresh: Long = 29, wait: Long = 500, net: Int = 0) =
        stats.update(InputWindow(29, rate, 0, 1000), fresh, 30, wait, 500, 500, 0, 10, net)
    check(add(56, wait = 5317).startsWith("Video queued"))
    repeat(65) { add(750) }
    check(add(44, 3).startsWith("Possible repeated"))
    check(add(44) == "Monitoring")
    add(44)
    check(add(44) == "Low input bitrate")
    check(add(750, net = 90).startsWith("Send queue"))
    check(add(750) == "Monitoring")
    check(stats.summary().contains("5317"))
    check(stats.summary().contains("possible repeats 1"))
  }

  @Test fun lowLatencyAndAudioSafety() {
    val policy = PlayoutPolicy(250_000, 30)
    check(policy.limitDue(100_000, 3_000_000) == 600_000L)
    check(policy.limitDue(100_000, 130_000) == 130_000L)
    policy.arrival(1000)
    policy.arrival(1_770_000)
    check(policy.target == 500_000L)
    check(!policy.canResync(6_000_000, true, headers + nal(20)))
    check(policy.canResync(6_000_000, false, headers + nal(20)))
    val h = StreamHealth()
    h.reset(100)
    h.input(200, 30, false, 10_000)
    h.input(300, 30, false, 10_000)
    check(h.clock.repeats == 1)
    h.reset(400)
    check(h.clock.repeats == 0)
  }

  @Test fun micInputAndRejectedBytesAreSessionScoped() {
    val h = StreamHealth()
    h.reset(100)
    h.pcm(220, 960, 640)
    h.pcm(240, 960, 0)
    check(h.lastPcm == 240L && h.rejectedPcmBytes.get() == 1280L)
    h.reset(300)
    check(h.lastPcm == 0L && h.rejectedPcmBytes.get() == 0L)
  }

  @Test fun stableDefaultsMatchTestedVideoOnlyProfile() {
    val s = LiveSettings()
    check(s.quality == LiveQuality.HIGH && s.fps == 30 && s.mode == LiveMode.COMPATIBLE)
    check(s.videoBitrateKbps == 4000 && s.smoothingMs == 250)
    check(s.audioSource == LiveAudioSource.NONE && s.autoReconnect)
    check(!s.previewWhileLive && !s.fullLog && !s.adaptiveBitrate)
    check(s.url.isBlank())
  }
}
