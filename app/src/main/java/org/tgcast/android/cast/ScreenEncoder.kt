// SPDX-License-Identifier: AGPL-3.0-or-later
// Screen capture and hardware encoding: MediaProjection mirrors the screen into a virtual display
// whose surface is MediaCodec's input, so frames never pass through app memory. The virtual display
// is always 1920x1080: the goggles have no scaler (a smaller stream would be a small picture in the
// middle, tinkerglass mods/pcdisplay/web/stream.ts), and the system letterboxes the phone's screen
// into it. Output: Annex-B access units; key frames carry the parameter sets in front, as the
// bridge's decoder expects at every IDR.
package org.tgcast.android.cast

import org.tgcast.android.Lang
import org.tgcast.android.tr
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Bundle
import android.util.Log
import org.tgcast.android.bridge.Ep

data class EncoderChoice(val mime: String, val codec: Int, val name: String)

class ScreenEncoder(
    private val projection: MediaProjection,
    private val settings: CastSettings,
    private val densityDpi: Int,
    private val onAccessUnit: (key: Boolean, data: ByteArray) -> Unit,
    private val onError: (String) -> Unit,
) {
    companion object {
        const val W = 1920
        const val H = 1080
        private const val TAG = "ScreenEncoder"

        /** Hardware encoders for the codec, best first; software only if no hardware one exists. */
        fun encoders(mime: String): List<String> {
            val all = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(mime, true) } &&
                    runCatching { info.getCapabilitiesForType(mime).videoCapabilities.isSizeSupported(W, H) }.getOrDefault(false)
            }
            fun hw(i: MediaCodecInfo) = if (Build.VERSION.SDK_INT >= 29) i.isHardwareAccelerated
                else !i.name.startsWith("OMX.google.") && !i.name.startsWith("c2.android.")
            return all.sortedByDescending { hw(it) }.map { it.name }
        }

        fun available(): List<EncoderChoice> = buildList {
            if (encoders(MediaFormat.MIMETYPE_VIDEO_AVC).isNotEmpty()) add(EncoderChoice(MediaFormat.MIMETYPE_VIDEO_AVC, Ep.CODEC_H264, "H.264"))
            if (encoders(MediaFormat.MIMETYPE_VIDEO_HEVC).isNotEmpty()) add(EncoderChoice(MediaFormat.MIMETYPE_VIDEO_HEVC, Ep.CODEC_HEVC, "H.265 (HEVC)"))
        }
    }

    private var codec: MediaCodec? = null
    private var display: VirtualDisplay? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    private var csd: ByteArray? = null
    var encoderName: String = ""; private set
    var choice: EncoderChoice? = null; private set

    /** Opens the first encoder that accepts the configuration; H.265 falls back to H.264. */
    fun start() {
        val wanted = if (settings.codec == Ep.CODEC_HEVC) listOf(MediaFormat.MIMETYPE_VIDEO_HEVC, MediaFormat.MIMETYPE_VIDEO_AVC)
                     else listOf(MediaFormat.MIMETYPE_VIDEO_AVC)
        var lastError: Exception? = null
        outer@ for (mime in wanted) for (name in encoders(mime)) {
            val c = MediaCodec.createByCodecName(name)
            try {
                c.configure(format(mime, c.codecInfo), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec = c; encoderName = name
                choice = EncoderChoice(mime, if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) Ep.CODEC_HEVC else Ep.CODEC_H264,
                    if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) "H.265" else "H.264")
                break@outer
            } catch (e: Exception) {
                lastError = e; Log.w(TAG, "encoder $name refused: ${e.message}"); c.release()
            }
        }
        val c = codec ?: throw IllegalStateException(if (Lang.korean) "1920x1080 하드웨어 인코더를 열 수 없습니다: ${lastError?.message ?: "인코더 없음"}"
            else "cannot open a 1920x1080 hardware encoder: ${lastError?.message ?: "no encoder"}")
        val surface = c.createInputSurface()
        c.start()
        running = true
        display = projection.createVirtualDisplay("tgcast", W, H, densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null)
        thread = Thread({ drain(c) }, "encoder-drain").apply { start() }
    }

    private fun format(mime: String, info: MediaCodecInfo): MediaFormat = MediaFormat.createVideoFormat(mime, W, H).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, settings.bitrateMbps * 1_000_000)
        setInteger(MediaFormat.KEY_FRAME_RATE, settings.fps)
        setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, settings.gopSeconds)
        // a still screen still produces frames (the goggles' statistics and recovery need them)
        setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
        setInteger(MediaFormat.KEY_PRIORITY, 0)               // realtime
        val caps = info.getCapabilitiesForType(mime).encoderCapabilities
        if (caps.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR))
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
        if (Build.VERSION.SDK_INT >= 29) setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        if (Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
    }

    private fun drain(c: MediaCodec) {
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY) }
        val bi = MediaCodec.BufferInfo()
        try {
            while (running) {
                val i = c.dequeueOutputBuffer(bi, 100_000)
                if (i < 0) continue
                val buf = c.getOutputBuffer(i)
                if (buf != null && bi.size > 0) {
                    buf.position(bi.offset); buf.limit(bi.offset + bi.size)
                    val data = ByteArray(bi.size).also { buf.get(it) }
                    if (bi.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        csd = data
                    } else {
                        val key = bi.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        val au = if (key && csd != null && !startsWithParameterSet(data)) csd!! + data else data
                        onAccessUnit(key, au)
                    }
                }
                c.releaseOutputBuffer(i, false)
                if (bi.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        } catch (e: Exception) {
            if (running) onError(tr("인코더 오류: ${e.message}", "encoder error: ${e.message}"))
        }
    }

    /** Does the key frame already start with SPS/VPS (some encoders repeat them)? */
    private fun startsWithParameterSet(d: ByteArray): Boolean {
        val i = when {
            d.size > 4 && d[0] == 0.toByte() && d[1] == 0.toByte() && d[2] == 0.toByte() && d[3] == 1.toByte() -> 4
            d.size > 3 && d[0] == 0.toByte() && d[1] == 0.toByte() && d[2] == 1.toByte() -> 3
            else -> return false
        }
        val h = d[i].toInt() and 0xff
        return if (choice?.codec == Ep.CODEC_HEVC) ((h shr 1) and 0x3f) == 32 else (h and 0x1f) == 7
    }

    private var lastKeyRequest = 0L
    /** Ask for an IDR now (after drops, or when a new bridge session starts); throttled. */
    fun requestKeyFrame(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastKeyRequest < 300) return
        lastKeyRequest = now
        runCatching { codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    /** Change the bit rate while running. */
    fun setBitrate(mbps: Int) {
        runCatching { codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, mbps * 1_000_000) }) }
    }

    fun stop() {
        running = false
        runCatching { display?.release() }
        thread?.join(500)
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        display = null; codec = null
    }
}
