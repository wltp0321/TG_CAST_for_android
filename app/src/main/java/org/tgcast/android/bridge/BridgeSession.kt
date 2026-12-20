// SPDX-License-Identifier: AGPL-3.0-or-later
// One streaming session with the goggles' PC Display bridge (pcdisplay_bridge), on any Pipe:
// the USB video interface on the phone, a TCP socket to the host-built bridge in the tests.
// Same sequence as tinkerglass mods/pcdisplay/web/stream.ts: wait for Info, check the protocol
// version, send one Configure, send video only after it is acknowledged; Ping once a second
// (clock offset for the latency estimate); Quit on stop so a session bridge (-1) exits and the
// goggles' UI comes back.
package org.tgcast.android.bridge

import org.tgcast.android.Lang
import org.tgcast.android.tr
import org.tgcast.android.link.Pipe
import java.io.IOException
import java.util.ArrayDeque
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class BridgeException(message: String) : IOException(message)

data class SessionStats(
    val fps: Double, val mbps: Double, val sendToShownP50Ms: Double?, val decodeP50Ms: Double?,
    val droppedOnGoggles: Long, val droppedHere: Long, val sent: Long,
)

class BridgeSession(
    private val pipe: Pipe,
    val codec: Int = Ep.CODEC_H264,
    private val listener: Listener = object : Listener {},
) {
    interface Listener {
        fun onPose(p: Pose) {}
        fun onLog(line: String) {}
        fun onInfo(info: BridgeInfo) {}
        /** The session ended by itself (link lost, bridge gone); not called for [stop]. */
        fun onEnded(reason: String) {}
    }

    @Volatile var running = false; private set
    @Volatile var info: BridgeInfo? = null; private set

    // ---- writer: bounded video queue, control messages go first (port of writer.ts) ----
    private val lock = ReentrantLock()
    private val cond = lock.newCondition()
    private val control = ArrayDeque<ByteArray>()
    private val video = ArrayDeque<ByteArray>()
    @Volatile private var recovery = false
    @Volatile private var writerFailed: IOException? = null
    @Volatile private var closing = false
    private var busy = false   // a transfer is on its way (guarded by lock)

    /** True after video was dropped: the next frame sent must be a key frame. */
    val needsKeyframe get() = recovery

    private fun enqueueControl(b: ByteArray) = lock.withLock {
        writerFailed?.let { throw it }
        if (control.size >= 16) throw IOException("control queue full")
        control.add(b); cond.signalAll()
    }

    private fun writerLoop() {
        try {
            while (true) {
                val item = lock.withLock {
                    while (control.isEmpty() && video.isEmpty() && !closing) cond.await()
                    (control.pollFirst() ?: video.pollFirst())?.also { busy = true }
                } ?: break
                try { pipe.send(item) } finally { lock.withLock { busy = false; cond.signalAll() } }
            }
        } catch (e: IOException) {
            lock.withLock { writerFailed = e; video.clear(); control.clear(); cond.signalAll() }
            end("USB: ${e.message}")
        } catch (_: InterruptedException) {}
    }

    // ---- statistics ----
    private val statLock = Any()
    private var sent = 0L; private var bytes = 0L; private var droppedHere = 0L; private var droppedGoggles = 0L
    private val lat = ArrayList<Double>(); private val dec = ArrayList<Double>()
    private var lastT = nowUs(); private var lastSent = 0L; private var lastBytes = 0L
    @Volatile private var offsetUs: Long? = null
    private var bestRtt = Long.MAX_VALUE

    private val infoF = CompletableFuture<BridgeInfo>()
    private val ackF = CompletableFuture<Int>()
    private var reader: Thread? = null
    private var writer: Thread? = null
    private var pinger: Thread? = null
    @Volatile private var ended = false

    /** Runs the handshake; throws with a reason people can act on. */
    fun start(timeoutMs: Long = 5000) {
        running = true
        reader = Thread({ readLoop() }, "bridge-reader").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }
        writer = Thread({ writerLoop() }, "bridge-writer").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }
        enqueueControl(EyepieceWire.ping(nowUs()))
        val v = try { infoF.get(timeoutMs, TimeUnit.MILLISECONDS) } catch (e: TimeoutException) {
            abandon(); throw BridgeException(tr("고글의 PC Display 브리지가 응답하지 않습니다", "the goggles' PC Display bridge does not answer"))
        } catch (e: Exception) {
            abandon(); throw BridgeException(tr("브리지 연결 실패: ${e.cause?.message ?: e.message}", "bridge connection failed: ${e.cause?.message ?: e.message}"))
        }
        if (v.version != Ep.VERSION) {
            abandon(); throw BridgeException(tr("브리지 프로토콜 ${v.version}, 이 앱은 ${Ep.VERSION}: 고글의 모드를 업데이트하세요", "bridge protocol ${v.version}, this app speaks ${Ep.VERSION}: update the goggles' mods"))
        }
        enqueueControl(EyepieceWire.configure("1", codec))
        val status = try { ackF.get(timeoutMs, TimeUnit.MILLISECONDS) } catch (e: Exception) { -1 }
        if (status != Ep.CONFIGURE_READY) {
            abandon()
            throw BridgeException(when (status) {
                Ep.CONFIGURE_UNSUPPORTED -> tr("브리지가 이미 다른 화면을 표시 중입니다: 고글에서 PC Display를 닫고 다시 시작하세요", "the bridge already shows another stream: close PC Display on the goggles and start again")
                -1 -> tr("브리지가 스트림 설정에 응답하지 않았습니다", "the bridge did not answer the stream setup")
                else -> tr("브리지가 스트림을 거부했습니다 (상태 $status)", "the bridge refused the stream (status $status)")
            })
        }
        pinger = Thread({
            try { while (running) { Thread.sleep(1000); enqueueControl(EyepieceWire.ping(nowUs())) } } catch (_: Exception) {}
        }, "bridge-ping").apply { isDaemon = true; start() }
    }

    private fun readLoop() {
        val records = RecordReader()
        try {
            while (true) {
                val chunk = pipe.recv()
                for (r in records.push(chunk)) onMessage(EyepieceWire.decode(r))
            }
        } catch (e: Exception) {
            infoF.completeExceptionally(e)
            if (running) end(tr("브리지와의 연결이 끊겼습니다: ${e.message}", "connection to the bridge lost: ${e.message}"))
        }
    }

    private fun onMessage(m: Incoming) {
        when (m) {
            is Incoming.Info -> { info = m.info; listener.onInfo(m.info); infoF.complete(m.info) }
            is Incoming.ConfigureAck -> if (m.id == "1") ackF.complete(m.status)
            is Incoming.PoseMsg -> listener.onPose(m.pose)
            is Incoming.Log -> listener.onLog(m.line)
            is Incoming.Pong -> synchronized(statLock) {
                val rtt = nowUs() - m.pcUs
                if (rtt in 0 until bestRtt) { bestRtt = rtt; offsetUs = m.deviceUs - (m.pcUs + rtt / 2) }
            }
            is Incoming.Frame -> synchronized(statLock) {
                dec.add(m.frame.decodeUs / 1000.0)
                droppedGoggles = m.frame.dropped
                offsetUs?.let { lat.add((m.frame.shownUs - it - m.frame.ptsUs) / 1000.0) }
            }
            else -> {}
        }
    }

    /**
     * Queue one encoded access unit (Annex-B; a key frame carries its parameter sets). Returns false
     * when it was dropped (queue full, or waiting for a key frame after a drop).
     */
    fun sendVideo(ptsUs: Long, key: Boolean, accessUnit: ByteArray): Boolean {
        if (!running) return false
        val rec = EyepieceWire.video(ptsUs, codec, key, accessUnit)
        return lock.withLock {
            writerFailed?.let { return false }
            if (recovery && !key) { droppedHere++; return false }
            if (video.size >= 4) { recovery = true; droppedHere++; return false }
            if (key) recovery = false
            video.add(rec); cond.signalAll()
            synchronized(statLock) { sent++; bytes += accessUnit.size }
            true
        }
    }

    fun setHeadTracking(on: Boolean) { if (running) runCatching { enqueueControl(EyepieceWire.control(Ep.OP_HEADTRACK, on)) } }
    fun recenter() { if (running) runCatching { enqueueControl(EyepieceWire.control(Ep.OP_RECENTER)) } }

    fun stats(): SessionStats = synchronized(statLock) {
        val t = nowUs(); val dt = (t - lastT).coerceAtLeast(1) / 1e6
        val s = SessionStats(
            fps = (sent - lastSent) / dt, mbps = (bytes - lastBytes) * 8 / dt / 1e6,
            sendToShownP50Ms = pct(lat), decodeP50Ms = pct(dec),
            droppedOnGoggles = droppedGoggles, droppedHere = droppedHere, sent = sent,
        )
        lastT = t; lastSent = sent; lastBytes = bytes; lat.clear(); dec.clear()
        s
    }

    private fun end(reason: String) {
        if (ended) return
        ended = true
        running = false
        shutdown()
        listener.onEnded(reason)
    }

    private fun abandon() { ended = true; running = false; shutdown() }

    private fun shutdown() {
        lock.withLock { closing = true; video.clear(); cond.signalAll() }
        pinger?.interrupt()
        runCatching { pipe.close() }
    }

    /** Ask the bridge to quit (a -1 bridge exits and the goggles' UI is back), then close. */
    fun stop() {
        if (ended) return
        ended = true
        running = false
        lock.withLock { video.clear() }
        runCatching { enqueueControl(EyepieceWire.control(Ep.OP_QUIT)) }
        val deadline = System.currentTimeMillis() + 1000
        lock.withLock {
            while ((control.isNotEmpty() || busy) && writerFailed == null && System.currentTimeMillis() < deadline)
                cond.await(50, TimeUnit.MILLISECONDS)
        }
        shutdown()
    }

    companion object {
        fun nowUs(): Long = System.nanoTime() / 1000
        private fun pct(v: List<Double>, q: Double = 0.5): Double? =
            if (v.isEmpty()) null else v.sorted()[minOf(v.size - 1, (v.size * q).toInt())]
    }
}
