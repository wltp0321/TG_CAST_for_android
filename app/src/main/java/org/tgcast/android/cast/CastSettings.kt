// SPDX-License-Identifier: AGPL-3.0-or-later
package org.tgcast.android.cast

import org.tgcast.android.Lang
import org.tgcast.android.tr
import android.content.Context
import org.tgcast.android.bridge.Ep

/**
 * Stream settings. The picture size is fixed at the goggles' panel, 1920x1080; quality is set by
 * bit rate, frame rate, codec and key-frame interval.
 */
data class CastSettings(
    val bitrateMbps: Int = 12,
    val fps: Int = 60,
    val codec: Int = Ep.CODEC_H264,
    val gopSeconds: Float = 2f,
    val autoReconnect: Boolean = true,
    val headTracking: Boolean = false,
) {
    companion object {
        val BITRATES = 2..40
        val FPS = listOf(30, 60)
        val GOPS = listOf(1f, 2f, 4f)
        val PRESETS get() = listOf(
            Triple(tr("절전", "Power saving"), 6, 30),
            Triple(tr("균형", "Balanced"), 12, 60),
            Triple(tr("고화질", "High quality"), 24, 60),
        )

        private const val P = "cast"
        fun load(c: Context): CastSettings {
            val p = c.getSharedPreferences(P, Context.MODE_PRIVATE)
            return CastSettings(
                bitrateMbps = p.getInt("bitrate", 12).coerceIn(BITRATES),
                fps = p.getInt("fps", 60).takeIf { it in FPS } ?: 60,
                codec = p.getInt("codec", Ep.CODEC_H264),
                gopSeconds = p.getFloat("gop", 2f),
                autoReconnect = p.getBoolean("reconnect", true),
                headTracking = p.getBoolean("headtrack", false),
            )
        }
    }

    fun save(c: Context) {
        c.getSharedPreferences(P, Context.MODE_PRIVATE).edit()
            .putInt("bitrate", bitrateMbps).putInt("fps", fps).putInt("codec", codec).putFloat("gop", gopSeconds)
            .putBoolean("reconnect", autoReconnect).putBoolean("headtrack", headTracking).apply()
    }
}
