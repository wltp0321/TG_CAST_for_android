// SPDX-License-Identifier: AGPL-3.0-or-later
// The control link: tinkerglass's control protocol on one of the two control interfaces of the
// tinkerglass USB mode (served on the goggles by core.link). Port of tinkerglass host/core/src/link.ts.
package org.tgcast.android.link

import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** A bidirectional byte pipe: a USB bulk endpoint pair, or a TCP socket in tests. */
interface Pipe : Closeable {
    /** One transfer (the control link frames one message per transfer). */
    @Throws(IOException::class) fun send(data: ByteArray)
    /** The next transfer's bytes; blocks; throws when the pipe is closed or lost. */
    @Throws(IOException::class) fun recv(): ByteArray
}

class LinkException(message: String, val code: Int = -1) : IOException(message)

object LinkFrame {
    const val MAGIC = 0x54           // 'T'
    const val VERSION = 1
    const val HEADER = 8
    const val PAYLOAD_MAX = 16384    // contract/device.json limits.link_payload_max
    const val FILE_CHUNK = 12 * 1024 // ReadFile/WriteFile piece, the server's limit

    fun frame(payload: ByteArray): ByteArray {
        require(payload.size <= PAYLOAD_MAX) { "control message of ${payload.size} bytes is too large" }
        val b = ByteBuffer.allocate(HEADER + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put(MAGIC.toByte()).put(VERSION.toByte()).putShort(0).putInt(payload.size).put(payload)
        return b.array()
    }
}

/** Joins transfers into frames; drops what is not a frame (another version, unknown flags). */
class FrameReader {
    private var buf = ByteArray(0)
    fun push(chunk: ByteArray): List<ByteArray> {
        buf += chunk
        val out = ArrayList<ByteArray>()
        while (true) {
            if (buf.isNotEmpty() && (buf[0].toInt() and 0xff) != LinkFrame.MAGIC) { buf = ByteArray(0); break }
            if (buf.size < LinkFrame.HEADER) break
            val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
            val flags = bb.getShort(2).toInt() and 0xffff
            val n = bb.getInt(4).toLong() and 0xffffffffL
            if ((buf[1].toInt() and 0xff) != LinkFrame.VERSION || flags != 0 || n > LinkFrame.PAYLOAD_MAX) { buf = ByteArray(0); break }
            if (buf.size < LinkFrame.HEADER + n) break
            out.add(buf.copyOfRange(LinkFrame.HEADER, LinkFrame.HEADER + n.toInt()))
            buf = buf.copyOfRange(LinkFrame.HEADER + n.toInt(), buf.size)
        }
        return out
    }
}

/**
 * One client of core.link. [hello] first; then requests from any thread. A reader thread takes
 * responses (by id) and events; [onEvent] also gets a Closing when the pipe is lost.
 */
class ControlLink(private val pipe: Pipe, private val onEvent: (LinkEvent) -> Unit = {}) : Closeable {
    private val pending = ConcurrentHashMap<Int, CompletableFuture<Response>>()
    private val nextId = AtomicInteger(1)
    private val welcomeF = CompletableFuture<Welcome>()
    @Volatile private var closed = false
    @Volatile var welcome: Welcome? = null; private set
    private val sendLock = Any()

    private val reader = Thread({ readLoop() }, "control-link-reader").apply { isDaemon = true }

    private fun readLoop() {
        val frames = FrameReader()
        var why = "the control link closed"
        try {
            while (!closed) {
                val chunk = pipe.recv()
                for (f in frames.push(chunk)) {
                    when (val m = try { ServerMessages.decode(f) } catch (_: Exception) { ServerMessage.Unknown }) {
                        is ServerMessage.W -> { welcome = m.v; welcomeF.complete(m.v) }
                        // a reply to an earlier client may still be queued: only answers after our Welcome count
                        is ServerMessage.R -> if (welcomeF.isDone) pending.remove(m.v.id)?.complete(m.v)
                        is ServerMessage.E -> if (welcomeF.isDone) onEvent(m.v)
                        ServerMessage.Unknown -> {}
                    }
                }
            }
        } catch (e: IOException) {
            why = e.message ?: why
        }
        val err = LinkException(if (closed) "closed" else "USB connection lost: $why")
        welcomeF.completeExceptionally(err)
        pending.values.forEach { it.completeExceptionally(err) }
        pending.clear()
        if (!closed) onEvent(LinkEvent.Closing(why))
    }

    private fun send(payload: ByteArray) = synchronized(sendLock) { pipe.send(LinkFrame.frame(payload)) }

    fun hello(role: Int, client: String, timeoutMs: Long = 5000): Welcome {
        reader.start()
        send(ClientMessages.hello(role, client))
        return await(welcomeF, timeoutMs, "the goggles did not answer Hello (is the tinkerglass session running?)")
    }

    private fun <T> await(f: CompletableFuture<T>, ms: Long, what: String): T = try {
        f.get(ms, TimeUnit.MILLISECONDS)
    } catch (e: TimeoutException) {
        throw LinkException(what)
    } catch (e: ExecutionException) {
        throw (e.cause as? IOException) ?: LinkException(e.cause?.message ?: what)
    }

    fun request(body: RequestBody, timeoutMs: Long = 8000): Response {
        if (closed) throw LinkException("the control link is closed")
        val id = nextId.getAndIncrement()
        val f = CompletableFuture<Response>()
        pending[id] = f
        try {
            send(ClientMessages.request(id, body))
            return await(f, timeoutMs, "no answer from the goggles within ${timeoutMs / 1000} s")
        } finally {
            pending.remove(id)
        }
    }

    private fun ok(r: Response): Response {
        if (r.code != Code.OK) throw LinkException(r.message.ifEmpty { Code.describe(r.code) }, r.code)
        return r
    }

    fun subscribe(topics: List<Int>) = send(ClientMessages.subscribe(topics))

    fun status(): Status = (ok(request(RequestBody.GetStatus)).body as? ResponseBody.StatusR)?.v
        ?: throw LinkException("status: no body")

    fun launch(l: RequestBody.Launch): Launched {
        val r = request(l, l.readyTimeoutMs + 6000L)
        if (r.code != Code.OK && r.code != Code.ALREADY_RUNNING) throw LinkException(r.message.ifEmpty { Code.describe(r.code) }, r.code)
        return (r.body as? ResponseBody.LaunchR)?.v ?: Launched(0, false)
    }

    fun getConfig(mod: String = ""): List<ModConfig> =
        (ok(request(RequestBody.GetConfig(mod))).body as? ResponseBody.ConfigR)?.mods.orEmpty()

    fun setConfig(mod: String, values: List<Setting>, apply: Boolean): ConfigSet =
        (ok(request(RequestBody.SetConfig(mod, values, apply))).body as? ResponseBody.ConfigSetR)?.v
            ?: ConfigSet(emptyList(), false, false)

    fun schema(mod: String): ModSchema = (ok(request(RequestBody.GetSchema(mod))).body as? ResponseBody.SchemaR)?.v
        ?: throw LinkException("schema: no body")

    fun diskUsage(): String = (ok(request(RequestBody.GetDiskUsage)).body as? ResponseBody.DiskUsageR)?.df.orEmpty()

    fun reload() { ok(request(RequestBody.Reload, 15000)) }

    fun power(action: Int) { ok(request(RequestBody.Power(action), 10000)) }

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

    /** Write a whole file in pieces (not below /system or /vendor). */
    fun writeFile(path: String, data: ByteArray) {
        var off = 0
        do {
            val n = minOf(LinkFrame.FILE_CHUNK, data.size - off)
            val last = off + n >= data.size
            ok(request(RequestBody.WriteFile(path, off.toLong(), data.copyOfRange(off, off + n), last)))
            off += n
        } while (!last)
    }

    override fun close() {
        if (closed) return
        closed = true
        try { pipe.close() } catch (_: IOException) {}
    }
}
