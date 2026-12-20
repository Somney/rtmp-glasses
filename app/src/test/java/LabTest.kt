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
}
