// SPDX-License-Identifier: AGPL-3.0-or-later
// The PC Display bridge protocol (eyepiece-pc contract/eyepiece-rpc.proto, version 4): a protobuf
// Envelope behind a 4-byte big-endian length, on the goggles' USB video interface. Port of
// tinkerglass mods/pcdisplay/web/wire.ts (only the messages a streaming client uses).
package org.tgcast.android.bridge

import org.tgcast.android.proto.ProtoFields
import org.tgcast.android.proto.ProtoWriter
import java.io.IOException
import java.nio.ByteBuffer

object Ep {
    const val VERSION = 4
    const val MAX_RECORD = 4 shl 20

    // Envelope field numbers (permanent)
    const val ID = 1; const val LOG = 32; const val POSE = 33; const val VIDEO = 50; const val PING = 51
    const val CONTROL = 52; const val GUI_ALPHA = 56; const val PONG = 57; const val FRAME = 58; const val INFO = 59
    const val GUI_ALPHA_ACK = 62; const val PANE_ALPHA_ACK = 64; const val CONFIGURE = 65; const val CONFIGURE_ACK = 66

    const val CODEC_H264 = 0; const val CODEC_HEVC = 1
    const val LAYOUT_MONO = 0
    const val OP_RECENTER = 1; const val OP_QUIT = 2; const val OP_HEADTRACK = 3
    const val CONFIGURE_READY = 0; const val CONFIGURE_INVALID = 1; const val CONFIGURE_FAILED = 2; const val CONFIGURE_UNSUPPORTED = 3
}

data class BridgeInfo(val version: Int, val width: Int, val height: Int, val decoder: Int, val headtrack: Int, val flags: Long)
data class Pose(val yaw: Float, val pitch: Float, val roll: Float, val deviceUs: Long, val active: Boolean, val source: Int)
data class FrameReport(val ptsUs: Long, val receivedUs: Long, val shownUs: Long, val decodeUs: Long, val convertUs: Long, val queueDepth: Int, val dropped: Long)

sealed class Incoming {
    data class Info(val info: BridgeInfo) : Incoming()
    data class PoseMsg(val pose: Pose) : Incoming()
    data class Pong(val pcUs: Long, val deviceUs: Long) : Incoming()
    data class Frame(val frame: FrameReport) : Incoming()
    data class Log(val line: String) : Incoming()
    data class ConfigureAck(val id: String, val status: Int) : Incoming()
    data class Ack(val id: String, val status: Int) : Incoming()
    data class Unknown(val tag: Int) : Incoming()
}

object EyepieceWire {
    private fun envelope(tag: Int, body: ProtoWriter, id: String? = null): ByteArray {
        val e = ProtoWriter()
        if (id != null) e.string(Ep.ID, id)
        e.message(tag, body)
        return record(e.finish())
    }

    /** A record: the 4-byte big-endian length, then the Envelope. */
    fun record(env: ByteArray): ByteArray = ByteBuffer.allocate(4 + env.size).putInt(env.size).put(env).array()

    fun configure(id: String, codec: Int, layout: Int = Ep.LAYOUT_MONO) =
        envelope(Ep.CONFIGURE, ProtoWriter().uint(1, codec).uint(2, layout), id)

    fun video(ptsUs: Long, codec: Int, key: Boolean, accessUnit: ByteArray) =
        envelope(Ep.VIDEO, ProtoWriter().int(1, ptsUs).uint(2, codec).bool(3, key).bytes(4, accessUnit))

    fun ping(pcUs: Long) = envelope(Ep.PING, ProtoWriter().int(1, pcUs))

    fun control(operation: Int, enabled: Boolean = false) =
        envelope(Ep.CONTROL, ProtoWriter().uint(1, operation).bool(2, enabled))

    fun decode(b: ByteArray): Incoming {
        val e = ProtoFields.parse(b)
        val id = e.string(Ep.ID)
        for (tag in e.fields) {
            if (tag == Ep.ID) continue
            val m = e.message(tag) ?: continue
            return when (tag) {
                Ep.INFO -> Incoming.Info(BridgeInfo(m.int(1), m.int(2), m.int(3), m.int(4), m.int(5), m.uint(6)))
                Ep.POSE -> Incoming.PoseMsg(Pose(m.float(1), m.float(2), m.float(3), m.long(4), m.bool(5), m.int(6)))
                Ep.PONG -> Incoming.Pong(m.long(1), m.long(2))
                Ep.FRAME -> Incoming.Frame(FrameReport(m.long(1), m.long(2), m.long(3), m.long(4), m.long(5), m.int(6), m.long(7)))
                Ep.LOG -> Incoming.Log(m.string(1))
                Ep.CONFIGURE_ACK -> Incoming.ConfigureAck(id, m.int(2))
                Ep.GUI_ALPHA_ACK, Ep.PANE_ALPHA_ACK -> Incoming.Ack(id, m.int(2))
                else -> Incoming.Unknown(tag)
            }
        }
        return Incoming.Unknown(0)
    }
}

/** Cuts a byte stream into records (Envelopes without the length prefix). */
class RecordReader {
    private var buf = ByteArray(0)
    @Throws(IOException::class)
    fun push(chunk: ByteArray): List<ByteArray> {
        buf += chunk
        val out = ArrayList<ByteArray>()
        var pos = 0
        while (buf.size - pos >= 4) {
            val len = ByteBuffer.wrap(buf, pos, 4).int
            if (len <= 0 || len > Ep.MAX_RECORD) throw IOException("bad record length $len")
            if (buf.size - pos < 4 + len) break
            out.add(buf.copyOfRange(pos + 4, pos + 4 + len))
            pos += 4 + len
        }
        if (pos > 0) buf = buf.copyOfRange(pos, buf.size)
        return out
    }
}
