package com.meta.wearable.dat.externalsampleapps.cameraaccess.stream

// MARK: - H.265 Annex-B helpers

internal object HevcNals {
  const val VPS = 32
  const val SPS = 33
  const val PPS = 34
  /** IRAP pictures (BLA/IDR/CRA): a decoder can start here. */
  val IRAP_RANGE = 16..21

  private val START_CODE = byteArrayOf(0, 0, 0, 1)

  /** A NAL unit's payload position inside its frame (start code excluded). */
  class Nal(val type: Int, val start: Int, val end: Int) {
    val size: Int
      get() = end - start

    fun withStartCode(data: ByteArray): ByteArray {
      val out = ByteArray(4 + size)
      START_CODE.copyInto(out, 0)
      data.copyInto(out, 4, start, end)
      return out
    }
  }

  fun split(data: ByteArray): List<Nal> {
    val out = ArrayList<Nal>()
    var payloadStart = -1
    var i = 0
    while (i + 2 < data.size) {
      if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
        if (payloadStart >= 0) {
          var end = i
          // A 4-byte start code's leading zero belongs to the start code.
          if (end > payloadStart && data[end - 1].toInt() == 0) end--
          add(out, data, payloadStart, end)
        }
        payloadStart = i + 3
        i += 3
      } else {
        i++
      }
    }
    if (payloadStart >= 0 && payloadStart < data.size) add(out, data, payloadStart, data.size)
    return out
  }

  private fun add(out: MutableList<Nal>, data: ByteArray, start: Int, end: Int) {
    if (end - start < 2) return
    val type = (data[start].toInt() shr 1) and 0x3F
    out.add(Nal(type, start, end))
  }

  /** Re-assembles [nals] from [data] into one Annex-B buffer. */
  fun join(data: ByteArray, nals: List<Nal>): ByteArray {
    val out = ByteArray(nals.sumOf { it.size + 4 })
    var offset = 0
    for (nal in nals) {
      START_CODE.copyInto(out, offset)
      data.copyInto(out, offset + 4, nal.start, nal.end)
      offset += 4 + nal.size
    }
    return out
  }
}

// The SDK supplies one compressed picture per VideoFrame. Keep every slice together.
internal class HevcGate {
  private val params = sortedMapOf<Int, ByteArray>()
  private var waiting = true

  fun discontinuity(clearConfig: Boolean = false) {
    waiting = true
    if (clearConfig) params.clear()
  }

  fun accept(data: ByteArray, submit: (ByteArray, Boolean, Boolean) -> Unit) {
    val nals = HevcNals.split(data)
    val picture = nals.filter { nal ->
      if (nal.type !in 32..34) return@filter true
      val value = nal.withStartCode(data)
      if (!value.contentEquals(params[nal.type])) {
        params[nal.type] = value
        waiting = true
      }
      false
    }
    if (picture.none { it.type in 0..31 }) return
    val key = picture.any { it.type in HevcNals.IRAP_RANGE }
    if (waiting) {
      if (!key || params.size != 3) return
      waiting = false
      submit(params.getValue(32) + params.getValue(33) + params.getValue(34), false, true)
    }
    submit(if (picture.size == nals.size) data else HevcNals.join(data, picture), key, false)
  }
}
