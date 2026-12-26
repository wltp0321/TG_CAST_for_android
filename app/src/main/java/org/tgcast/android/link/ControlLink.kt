// SPDX-License-Identifier: AGPL-3.0-or-later
// One connection to core.link (tinkerglass's control link, protocol V2): the control messages on
// channel 0 and the streams this client opened (StreamOpen) on channels 1-255, all on one link
// interface of the tinkerglass USB mode. Port of tinkerglass host/core/src/link.ts.
package org.tgcast.android.link

import org.tgcast.android.tr
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** A bidirectional byte pipe: a USB bulk endpoint pair, a socket in tests, or a link stream. */
interface Pipe : Closeable {
    /** One transfer (the link frames one frame per transfer). */
    @Throws(IOException::class) fun send(data: ByteArray)
    /** The next bytes; blocks; throws when the pipe is closed or lost. */
    @Throws(IOException::class) fun recv(): ByteArray
}

class LinkException(message: String, val code: Int = -1) : IOException(message)

/**
 *   u8 'T' (0x54) | u8 frame version (1) | u8 channel | u8 0 | u32le length | payload
 */
object LinkFrame {
    const val MAGIC = 0x54
    const val VERSION = 1
    const val HEADER = 8
    const val PAYLOAD_MAX = 16384          // channel 0 (limits.link_payload_max)
    const val STREAM_CHUNK_MAX = 65536     // a stream frame (limits.link_stream_chunk)
    /** What this app puts in one stream frame: the frame (8 + 16000 bytes) fits one USB transfer
     *  and is not a multiple of the packet size, so no zero-length packet follows it. */
    const val STREAM_SEND_CHUNK = 16000
    const val FILE_CHUNK = 12 * 1024

    fun frame(payload: ByteArray, channel: Int = 0, off: Int = 0, len: Int = payload.size): ByteArray {
        require(channel in 0..255)
        require(len <= (if (channel == 0) PAYLOAD_MAX else STREAM_CHUNK_MAX)) { "frame of $len bytes is too large" }
        val b = ByteBuffer.allocate(HEADER + len).order(ByteOrder.LITTLE_ENDIAN)
        b.put(MAGIC.toByte()).put(VERSION.toByte()).put(channel.toByte()).put(0).putInt(len).put(payload, off, len)
        return b.array()
    }
}

class Frame(val channel: Int, val payload: ByteArray)

/** Joins transfers into frames; drops what is not a frame (another version, a nonzero byte 3). */
class FrameReader {
    private var buf = ByteArray(0)
    fun push(chunk: ByteArray): List<Frame> {
        buf += chunk
        val out = ArrayList<Frame>()
        var pos = 0
        while (true) {
            if (pos < buf.size && (buf[pos].toInt() and 0xff) != LinkFrame.MAGIC) { pos = buf.size; break }
            if (buf.size - pos < LinkFrame.HEADER) break
            val bb = ByteBuffer.wrap(buf, pos, LinkFrame.HEADER).order(ByteOrder.LITTLE_ENDIAN)
            val version = buf[pos + 1].toInt() and 0xff
            val channel = buf[pos + 2].toInt() and 0xff
            val zero = buf[pos + 3].toInt()
            val n = bb.getInt(pos + 4).toLong() and 0xffffffffL
            val max = if (channel == 0) LinkFrame.PAYLOAD_MAX else LinkFrame.STREAM_CHUNK_MAX
            if (version != LinkFrame.VERSION || zero != 0 || n > max) { pos = buf.size; break }
            if (buf.size - pos < LinkFrame.HEADER + n) break
            out.add(Frame(channel, buf.copyOfRange(pos + LinkFrame.HEADER, pos + LinkFrame.HEADER + n.toInt())))
            pos += LinkFrame.HEADER + n.toInt()
        }
        buf = if (pos >= buf.size) ByteArray(0) else buf.copyOfRange(pos, buf.size)
        return out
    }
}

/**
 * One client of core.link. [hello] first; then requests from any thread. A reader thread takes
 * responses (by id), events and stream bytes; [onEvent] also gets a Closing when the pipe is lost.
 */
class ControlLink(private val pipe: Pipe, private val onEvent: (LinkEvent) -> Unit = {}) : Closeable {
    private val pending = ConcurrentHashMap<Int, CompletableFuture<Response>>()
    private val streams = ConcurrentHashMap<Int, LinkStream>()
    private val nextId = AtomicInteger(1)
    private val welcomeF = CompletableFuture<Welcome>()
    @Volatile private var closed = false
    @Volatile var welcome: Welcome? = null; private set
    private val sendLock = Any()

    private val reader = Thread({ readLoop() }, "control-link-reader").apply { isDaemon = true }

    private fun readLoop() {
        val frames = FrameReader()
        var why = tr("제어 링크가 닫혔습니다", "the control link closed")
        try {
            while (!closed) {
                val chunk = pipe.recv()
                for (f in frames.push(chunk)) {
                    if (f.channel != 0) { streams[f.channel]?.deliver(f.payload); continue }   // unknown channel: dropped
                    when (val m = try { ServerMessages.decode(f.payload) } catch (_: Exception) { ServerMessage.Unknown }) {
                        is ServerMessage.W -> { welcome = m.v; welcomeF.complete(m.v) }
                        // a reply to an earlier client may still be queued: only answers after our Welcome count
                        is ServerMessage.R -> if (welcomeF.isDone) {
                            // register an opened stream before anything else is read: its first
                            // frames may follow this answer at once
                            (m.v.body as? ResponseBody.StreamOpenedR)?.let { o -> streams.getOrPut(o.channel) { LinkStream(this, o.channel) } }
                            pending.remove(m.v.id)?.complete(m.v)
                        }
                        is ServerMessage.E -> if (welcomeF.isDone) {
                            val ev = m.v
                            if (ev is LinkEvent.StreamClosed) streams.remove(ev.channel)?.end(ev.reason)
                            onEvent(ev)
                        }
                        ServerMessage.Unknown -> {}
                    }
                }
            }
        } catch (e: IOException) {
            why = e.message ?: why
        }
        val err = LinkException(if (closed) "closed" else tr("USB 연결 끊김: $why", "USB connection lost: $why"))
        welcomeF.completeExceptionally(err)
        pending.values.forEach { it.completeExceptionally(err) }
        pending.clear()
        streams.values.forEach { it.end(why) }
        streams.clear()
        if (!closed) onEvent(LinkEvent.Closing(why))
    }

    internal fun sendFrame(payload: ByteArray, channel: Int = 0, off: Int = 0, len: Int = payload.size) =
        synchronized(sendLock) { pipe.send(LinkFrame.frame(payload, channel, off, len)) }

    /**
     * The handshake. Goggles with another protocol answer with their Welcome (and Closing): then
     * this says which side needs an update.
     */
    fun hello(role: Int, client: String, timeoutMs: Long = 5000): Welcome {
        reader.start()
        sendFrame(ClientMessages.hello(role, client))
        val w = await(welcomeF, timeoutMs, tr("고글이 응답하지 않습니다 (tinkerglass 세션이 실행 중인가요?)",
            "the goggles did not answer (is the tinkerglass session running?)"))
        if (w.protocol != PROTOCOL) throw LinkException(
            if (w.protocol < PROTOCOL) tr("고글의 tinkerglass ${w.version.ifEmpty { "(구버전)" }}는 제어 프로토콜 v${w.protocol}을 씁니다. 이 앱은 v${PROTOCOL}이 필요합니다: 고글의 tinkerglass를 최신 버전으로 업데이트하세요.",
                "The goggles' tinkerglass ${w.version.ifEmpty { "(old)" }} speaks control protocol v${w.protocol}; this app needs v$PROTOCOL: update tinkerglass on the goggles.")
            else tr("고글의 tinkerglass ${w.version}는 제어 프로토콜 v${w.protocol}을 씁니다. 이 앱(v${PROTOCOL})을 업데이트해야 합니다.",
                "The goggles' tinkerglass ${w.version} speaks control protocol v${w.protocol}; this app (v$PROTOCOL) needs an update."))
        return w
    }

    private fun <T> await(f: CompletableFuture<T>, ms: Long, what: String): T = try {
        f.get(ms, TimeUnit.MILLISECONDS)
    } catch (e: TimeoutException) {
        throw LinkException(what)
    } catch (e: ExecutionException) {
        throw (e.cause as? IOException) ?: LinkException(e.cause?.message ?: what)
    }

    fun request(body: RequestBody, timeoutMs: Long = 8000): Response {
        if (closed) throw LinkException(tr("제어 링크가 닫혔습니다", "the control link is closed"))
        val id = nextId.getAndIncrement()
        val f = CompletableFuture<Response>()
        pending[id] = f
        try {
            sendFrame(ClientMessages.request(id, body))
            return await(f, timeoutMs, tr("${timeoutMs / 1000}초 안에 고글이 답하지 않았습니다", "no answer from the goggles within ${timeoutMs / 1000} s"))
        } finally {
            pending.remove(id)
        }
    }

    private fun ok(r: Response): Response {
        if (r.code != Code.OK) throw LinkException(r.message.ifEmpty { Code.describe(r.code) }, r.code)
        return r
    }

    fun subscribe(topics: List<Int>) = sendFrame(ClientMessages.subscribe(topics))

    fun status(): Status = (ok(request(RequestBody.GetStatus)).body as? ResponseBody.StatusR)?.v
        ?: throw LinkException("status: no body")

    /** Start an app; also its pid when it already runs (ALREADY_RUNNING). ready_timeout is capped at 15 s. */
    fun launch(l: RequestBody.Launch): Launched {
        val r = request(l, minOf(l.readyTimeoutMs, 15000) + 6000L)
        if (r.code != Code.OK && r.code != Code.ALREADY_RUNNING) throw LinkException(r.message.ifEmpty { Code.describe(r.code) }, r.code)
        return (r.body as? ResponseBody.LaunchR)?.v ?: Launched(0, false)
    }

    fun getConfig(mod: String = ""): List<ModConfig> =
        (ok(request(RequestBody.GetConfig(mod))).body as? ResponseBody.ConfigR)?.mods.orEmpty()

    fun setConfig(mod: String, values: List<Setting>, apply: Boolean): ConfigSet =
        (ok(request(RequestBody.SetConfig(mod, values, apply))).body as? ResponseBody.ConfigSetR)?.v
            ?: ConfigSet(emptyList(), false, false)

    /** The mod's mod.json as installed (compact JSON): its settings' labels, ranges, help. */
    fun manifest(mod: String): String = (ok(request(RequestBody.GetManifest(mod))).body as? ResponseBody.ManifestR)?.json
        ?: throw LinkException("manifest: no body")

    fun diskUsage(): List<Mount> = (ok(request(RequestBody.GetDiskUsage)).body as? ResponseBody.DiskUsageR)?.mounts.orEmpty()

    fun reload() { ok(request(RequestBody.Reload, 15000)) }

    fun power(action: Int) { ok(request(RequestBody.Power(action), 10000)) }

    /**
     * A byte stream to a mod's stream socket (run/<service>/stream.sock), on its own channel of
     * this connection. With [pid] (a Launch's) only that process may answer.
     */
    fun openStream(service: String, pid: Int = 0): LinkStream {
        val r = ok(request(RequestBody.StreamOpen(service, pid), 6000))
        val ch = (r.body as? ResponseBody.StreamOpenedR)?.channel ?: throw LinkException("stream: no channel")
        return streams.getOrPut(ch) { LinkStream(this, ch) }
    }

    internal fun closeStream(s: LinkStream) {
        streams.remove(s.channel, s)
        if (closed) return
        // answered or not, the stream is over for us; do not wait for the goggles
        Thread({ runCatching { request(RequestBody.StreamClose(s.channel), 3000) } }, "stream-close").apply { isDaemon = true; start() }
    }

    /** The last [maxBytes] of a file (or all of it), in 12 KiB pieces. Null when it does not exist. */
    fun readTail(path: String, maxBytes: Int): ByteArray? {
        val first = (ok(request(RequestBody.ReadFile(path, -maxBytes.toLong(), LinkFrame.FILE_CHUNK))).body as? ResponseBody.FileR)?.v
            ?: return null
        if (!first.exists) return null
        val out = java.io.ByteArrayOutputStream()
        out.write(first.data)
        var off = first.offset + first.data.size
        while (off < first.size && first.data.isNotEmpty()) {
            val p = (ok(request(RequestBody.ReadFile(path, off, LinkFrame.FILE_CHUNK))).body as? ResponseBody.FileR)?.v ?: break
            if (p.data.isEmpty()) break
            out.write(p.data)
            off = p.offset + p.data.size
        }
        return out.toByteArray()
    }

    override fun close() {
        if (closed) return
        closed = true
        streams.values.forEach { it.end("closed") }
        streams.clear()
        try { pipe.close() } catch (_: IOException) {}
    }
}

/**
 * A link stream as a Pipe: bytes in [send] go out in frames of its channel; [recv] gives what the
 * mod sent; both throw once the stream ended (closed here, by the mod, or with the connection).
 */
class LinkStream internal constructor(private val link: ControlLink, val channel: Int) : Pipe {
    private val queue = LinkedBlockingQueue<ByteArray>()
    @Volatile var ended: String? = null; private set

    internal fun deliver(b: ByteArray) { if (ended == null && b.isNotEmpty()) queue.put(b) }

    internal fun end(reason: String) {
        if (ended != null) return
        ended = reason
        queue.offer(ByteArray(0))
    }

    private fun check() { ended?.let { throw IOException(tr("스트림 종료: $it", "the stream ended: $it")) } }

    override fun send(data: ByteArray) {
        var off = 0
        while (off < data.size) {
            check()
            val n = minOf(LinkFrame.STREAM_SEND_CHUNK, data.size - off)
            link.sendFrame(data, channel, off, n)
            off += n
        }
    }

    override fun recv(): ByteArray {
        while (true) {
            queue.peek()?.let { if (it.isNotEmpty()) return queue.take() }
            check()
            val b = queue.poll(250, TimeUnit.MILLISECONDS) ?: continue
            if (b.isNotEmpty()) return b
        }
    }

    override fun close() {
        if (ended == null) { end("closed"); link.closeStream(this) }
    }
}
