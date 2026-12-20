/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.meta.wearable.dat.externalsampleapps.cameraaccess.stream

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.LinkedBlockingQueue

class HevcDecoder(
    private val onPicture: () -> Unit = {},
    private val onFault: () -> Unit = {},
) {
  private val gate = HevcGate()
  private val fault = AtomicBoolean()


  companion object {
    private const val TAG = "HevcDecoder"
    private const val DATA_QUEUE_CAPACITY = 100
    // Hardware HEVC decoders that corrupt this stream into fragments/trash; the SDK's own decoder
    // skips them too. Prefer a software decoder instead (see createHevcDecoder).
    private val BLOCKED_DECODERS = setOf("OMX.Exynos.hevc.dec", "c2.mtk.hevc.decoder")
  }

  private class DecoderFrame(
      val data: ByteArray,
      val presentationTimeUs: Long = 0L,
      val isKeyFrame: Boolean = false,
      val isConfigFrame: Boolean = false,
  ) {
    val flags: Int
      get() {
        var bitmask = 0
        if (isKeyFrame) bitmask = bitmask or MediaCodec.BUFFER_FLAG_KEY_FRAME
        if (isConfigFrame) bitmask = bitmask or MediaCodec.BUFFER_FLAG_CODEC_CONFIG
        return bitmask
      }
  }

  // These references are torn down from stop() on the caller thread while MediaCodec callbacks may
  // still fire on the decoder thread. @Volatile is sufficient: each is a single reference assigned
  // on setup and nulled on teardown — no compound state, only publication visibility.
  @Volatile private var decoder: MediaCodec? = null
  @Volatile private var decoderThread: HandlerThread? = null
  private val incomingDataQueue = LinkedBlockingQueue<DecoderFrame>(DATA_QUEUE_CAPACITY)

  // Input buffers the codec has offered that no frame has filled yet. Locked because activation
  // and stop() clear it from outside the decoder thread: a codec reset invalidates every index.
  private val availableInputBuffers = ArrayDeque<Int>()
  @Volatile private var decoderHandler: Handler? = null
  private val feedRunnable = Runnable { feedInputBuffers() }

  @Volatile private var mediaFormat: MediaFormat? = null
  @Volatile private var active = false
  @Volatile private var outputSurface: Surface? = null

  fun start(width: Int, height: Int, surface: Surface) {
    outputSurface = surface
    mediaFormat =
        MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height).also { format
          ->
          format.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
          format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
          format.setInteger(MediaFormat.KEY_BIT_RATE, 750000)
        }
    try {
      ensureCodecsCreated()
    } catch (e: Exception) {
      Log.e(TAG, "Failed to create HEVC decoder: ${e.message}", e)
    }
  }

  fun decodeFrame(data: ByteArray, presentationTimeUs: Long) {
    if (fault.getAndSet(false) || incomingDataQueue.remainingCapacity() < 2) {
      onFault()
      resetInput()
    }
    gate.accept(data) { bytes, key, config ->
      if (!active) {
        active = true
        activateDecoder()
      }
      if (active) {
        incomingDataQueue.offer(DecoderFrame(bytes, if (config) 0L else presentationTimeUs, key, config))
        decoderHandler?.post(feedRunnable)
      }
    }
  }

  fun resetInput(clearConfig: Boolean = false) {
    gate.discontinuity(clearConfig)
    active = false
    decoderHandler = null
    incomingDataQueue.clear()
  }

  fun stop() {
    active = false
    decoderHandler = null
    incomingDataQueue.clear()
    synchronized(availableInputBuffers) { availableInputBuffers.clear() }
    try {
      decoder?.stop()
      decoder?.release()
    } catch (e: Exception) {
      Log.e(TAG, "Error stopping decoder: ${e.message}", e)
    }
    decoder = null
    decoderThread?.quit()
    decoderThread = null
    gate.discontinuity(true)
    outputSurface = null
  }

  private fun ensureCodecsCreated() {
    if (decoder == null) {
      decoder = createHevcDecoder()
    }
  }

  // Prefer a software HEVC decoder
  private fun createHevcDecoder(): MediaCodec {
    val mime = MediaFormat.MIMETYPE_VIDEO_HEVC
    val softwareName =
        MediaCodecList(MediaCodecList.ALL_CODECS)
            .codecInfos
            .firstOrNull { info ->
              !info.isEncoder &&
                  info.isSoftwareOnly &&
                  info.name !in BLOCKED_DECODERS &&
                  info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
            ?.name
    return if (softwareName != null) {
      Log.d(TAG, "Using software HEVC decoder: $softwareName")
      MediaCodec.createByCodecName(softwareName)
    } else {
      Log.w(TAG, "No software HEVC decoder found; using platform default")
      MediaCodec.createDecoderByType(mime)
    }
  }

  private fun activateDecoder() {
    try {
      ensureCodecsCreated()
      decoder?.let { codec ->
        decoderThread?.quit()
        val thread = HandlerThread("HevcDecoderThread", Process.THREAD_PRIORITY_VIDEO)
        thread.start()
        decoderThread = thread
        synchronized(availableInputBuffers) { availableInputBuffers.clear() }
        val handler = Handler(thread.looper)
        decoderHandler = handler

        codec.reset()
        mediaFormat?.let { format ->
          // Real-time priority, and low-latency mode where the decoder supports it, so frames
          // come out as soon as they're decoded instead of being held in the codec's pipeline.
          format.setInteger(MediaFormat.KEY_PRIORITY, 0)
          val lowLatency =
              runCatching {
                    codec.codecInfo
                        .getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC)
                        .isFeatureSupported(
                            android.media.MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
                  }
                  .getOrDefault(false)
          if (lowLatency) format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        codec.configure(mediaFormat, outputSurface, null, 0)
        codec.setCallback(
            object : MediaCodec.Callback() {
              override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
                if (decoderHandler !== handler) return
                synchronized(availableInputBuffers) { availableInputBuffers.addLast(index) }
                feedInputBuffers()
              }

              override fun onOutputBufferAvailable(
                  codec: MediaCodec,
                  index: Int,
                  info: MediaCodec.BufferInfo,
              ) {
                if (decoderHandler !== handler) return
                onOutputBuffer(codec, index, info)
              }

              override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                if (decoderHandler !== handler) return
                fault.set(true)
                Log.e(TAG, "Codec error: ${e.message}")
              }

              override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {}
            },
            // Deliver MediaCodec callbacks on our own decoder thread.
            handler,
        )
        codec.start()
      }
    } catch (e: MediaCodec.CodecException) {
      fault.set(true)
      Log.e(TAG, "Decoder activation codec exception: ${e.message}", e)
    } catch (e: Throwable) {
      fault.set(true)
      Log.e(TAG, "Decoder activation exception: ${e.message}", e)
    }
  }

  /**
   * Pairs queued frames with free input buffers until either runs out, without ever waiting for
   * one. The codec delivers decoded output on this same thread, so blocking here would hold every
   * decoded frame back until the next frame arrived. Mirrors SDK AsyncFrameHandler.
   */
  private fun feedInputBuffers() {
    val codec = decoder ?: return
    while (true) {
      // stop() clears this before releasing the codec, which it does from another thread.
      if (decoderHandler == null) return
      val (index, frame) =
          synchronized(availableInputBuffers) {
            if (availableInputBuffers.isEmpty()) {
              null
            } else {
              incomingDataQueue.poll()?.let { availableInputBuffers.removeFirst() to it }
            }
          } ?: return
      submit(codec, index, frame)
    }
  }

  private fun submit(codec: MediaCodec, index: Int, frame: DecoderFrame) {
    var bufferQueued = false
    try {
      val inputBuffer = codec.getInputBuffer(index)

      if (inputBuffer == null || !active) {
        codec.queueInputBuffer(index, 0, 0, 0, 0)
        bufferQueued = true
        return
      }

      inputBuffer.clear()
      inputBuffer.put(frame.data)
      codec.queueInputBuffer(
          index, 0, frame.data.size,
          frame.presentationTimeUs,
          frame.flags,
      )
      bufferQueued = true
    } catch (e: Throwable) {
      Log.e(TAG, "Input buffer error: ${e.message}", e)
      if (active) fault.set(true)
    } finally {
      if (!bufferQueued) {
        try {
          codec.queueInputBuffer(index, 0, 0, 0, 0)
        } catch (_: Throwable) {}
      }
    }
  }

  private fun onOutputBuffer(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
    try {
      if (!active || info.size == 0) {
        codec.releaseOutputBuffer(index, false)
        return
      }
      // Render directly to the Surface — the GPU handles YUV→RGB conversion.
      codec.releaseOutputBuffer(index, true)
      onPicture()
    } catch (e: Throwable) {
      Log.e(TAG, "Output buffer error: ${e.message}", e)
      try {
        codec.releaseOutputBuffer(index, false)
      } catch (_: Throwable) {}
    }
  }
}
