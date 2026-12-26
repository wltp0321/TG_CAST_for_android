// SPDX-License-Identifier: AGPL-3.0-or-later
// The goggles over Android's USB host API. tinkerglass's USB mode (contract/device.json "usb",
// layout links-v1, tinkerglass after 0.5.0) has two identical link interfaces, class ff subclass
// 54 protocol 1; a host claims the lowest free one, and each is a connection of its own that
// carries the control messages and the streams (the PC Display video among them). They are found
// by class/subclass/protocol, never by number. Each has one bulk OUT and one bulk IN endpoint;
// the goggles are high-speed only (512-byte packets). tinkerglass 0.5.0 and older had three
// interfaces (control 0 and 1, and video with protocol 3); such goggles answer with control
// protocol V1, and the app asks for a tinkerglass update.
//
// Reading: every IN endpoint always has one UsbRequest queued, and one thread per device reaps
// them (UsbDeviceConnection.requestWait) and hands the bytes to the pipe they belong to. Version
// 0.1.0 read with bulkTransfer and a 250 ms timeout instead: a timeout cancels the transfer, and
// bytes the goggles were sending at that moment were lost. The lost bytes broke the record
// stream, so the session ended as "USB disconnected". This happened mostly while another window
// had focus and the reader thread got less CPU. A queued request is never cancelled, so nothing
// is lost however late the thread runs.
package org.tgcast.android.usb

import org.tgcast.android.Lang
import org.tgcast.android.tr
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import android.os.Build
import org.tgcast.android.link.LinkException
import org.tgcast.android.link.Pipe
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** IN requests queued per interface. */
private const val IN_FLIGHT = 8
/** Largest single USB transfer, either direction (see UsbInterfacePipe.send). */
private const val CHUNK = 16384

object TgUsb {
    const val VID = 11427           // 0x2CA3
    const val PID = 32              // 0x0020
    const val CLASS = 0xff
    const val SUBCLASS = 0x54
    const val LINK_PROTOCOL = 1
    /** tinkerglass 0.5.0 and older: the separate video interface. */
    const val OLD_VIDEO_PROTOCOL = 3

    fun isGoggles(d: UsbDevice) = d.vendorId == VID && d.productId == PID

    fun find(m: UsbManager): UsbDevice? = m.deviceList.values.firstOrNull { isGoggles(it) }

    /** The interfaces with this protocol, lowest number first. */
    fun interfaces(d: UsbDevice, protocol: Int): List<UsbInterface> =
        (0 until d.interfaceCount).map { d.getInterface(it) }.filter {
            it.interfaceClass == CLASS && it.interfaceSubclass == SUBCLASS && it.interfaceProtocol == protocol
        }.sortedBy { it.id }

    /** True when the goggles enumerate in the tinkerglass USB mode (the mods are running). */
    fun inTinkerglassMode(d: UsbDevice) = interfaces(d, LINK_PROTOCOL).isNotEmpty()

    /** The USB layout of tinkerglass 0.5.0 and older. */
    fun oldLayout(d: UsbDevice) = interfaces(d, OLD_VIDEO_PROTOCOL).isNotEmpty()
}

/** One opened goggles device; interfaces are claimed one by one. */
class GogglesDevice(val device: UsbDevice, private val conn: UsbDeviceConnection, private val log: (String) -> Unit = {}) {
    private val claimed = HashSet<Int>()
    @Volatile var detached = false
    private val pipes = HashSet<UsbInterfacePipe>()
    private var reaper: Thread? = null

    /** Claims the lowest free link interface (another program may hold one). */
    @Synchronized
    fun openLink(): UsbInterfacePipe {
        if (detached) throw LinkException(tr("USB 연결이 닫혔습니다", "USB connection closed"))
        val links = TgUsb.interfaces(device, TgUsb.LINK_PROTOCOL)
        if (links.isEmpty()) throw LinkException(tr("고글에 tinkerglass 링크 인터페이스가 없습니다: tinkerglass USB 모드가 아닙니다 (고글 전원을 켠 뒤 모드가 시작되어야 합니다)",
            "the goggles have no tinkerglass link interface: not in the tinkerglass USB mode (the mods must start after the goggles power on)"))
        for (iface in links) {
            if (iface.id in claimed) continue
            var epIn: UsbEndpoint? = null
            var epOut: UsbEndpoint? = null
            for (i in 0 until iface.endpointCount) {
                val e = iface.getEndpoint(i)
                if (e.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (e.direction == UsbConstants.USB_DIR_IN) epIn = e else epOut = e
            }
            if (epIn == null || epOut == null) continue
            if (!conn.claimInterface(iface, true)) continue
            claimed.add(iface.id)
            val what = "link ${iface.id}"
            val pipe = UsbInterfacePipe(this, conn, iface, epIn, epOut, what) { p ->
                synchronized(this) { claimed.remove(iface.id); pipes.remove(p) }
            }
            pipe.startReading()
            pipes.add(pipe)
            if (reaper == null) reaper = Thread({ reap() }, "usb-reaper").apply { isDaemon = true; start() }
            return pipe
        }
        throw LinkException(tr("고글의 링크 인터페이스가 모두 사용 중입니다: 고글에 연결된 다른 앱(PC 등)을 닫거나 USB를 다시 꽂으세요",
            "every link interface of the goggles is in use: close other programs connected to the goggles, or plug them in again"))
    }

    /** Collects every finished IN request of this device and gives it back to its pipe. */
    private fun reap() {
        // must not wait behind the app in front: the goggles drop a client that stalls 0.5 s
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY) }
        while (!detached) {
            val r: UsbRequest? = try {
                conn.requestWait(1000)
            } catch (_: TimeoutException) {
                continue
            } catch (e: Exception) {
                null
            }
            if (r == null) {
                if (detached) break
                // requestWait fails only when the device is gone or the connection is closed
                log(tr("USB 읽기 대기 실패: 장치가 응답하지 않음", "USB read wait failed: the device does not respond"))
                synchronized(this) { pipes.toList() }.forEach { it.fail(tr("USB 장치가 응답하지 않습니다", "the USB device does not respond")) }
                break
            }
            (r.clientData as? UsbInterfacePipe.SlotOwner)?.pipe?.completed(r)
        }
    }

    fun close() {
        detached = true
        synchronized(this) { pipes.toList() }.forEach { it.fail(tr("USB 연결이 닫혔습니다", "USB connection closed")) }
        runCatching { conn.close() }
    }
}

/** A bulk endpoint pair as a Pipe. */
class UsbInterfacePipe(
    private val dev: GogglesDevice,
    private val conn: UsbDeviceConnection,
    private val iface: UsbInterface,
    private val epIn: UsbEndpoint,
    private val epOut: UsbEndpoint,
    private val what: String,
    private val released: (UsbInterfacePipe) -> Unit,
) : Pipe {
    @Volatile private var closed = false
    @Volatile private var failure: String? = null
    private val packet = epOut.maxPacketSize.takeIf { it > 0 } ?: 512
    // small IN buffers too: each queued request is one kernel allocation
    private val readSize = CHUNK
    private val sendLock = Any()

    /**
     * IN requests kept queued at all times. The goggles' bridge gives up on a client whose reading
     * stalls for 0.5 s (write_bulk_all in pcdisplay_bridge.c) and then drops the stream. With
     * several requests queued the kernel takes the goggles' frame reports and poses by itself,
     * however late this app's threads run (another window in front, a busy CPU).
     */
    /** What a queued request carries back to the reaper. */
    interface SlotOwner { val pipe: UsbInterfacePipe }
    private class Slot(override val pipe: UsbInterfacePipe, val request: UsbRequest, val buf: ByteBuffer) : SlotOwner
    private val slots = ArrayList<Slot>()
    private val received = LinkedBlockingQueue<ByteArray>()

    internal fun startReading() {
        repeat(IN_FLIGHT) {
            val r = UsbRequest()
            if (!r.initialize(conn, epIn)) throw LinkException(tr("$what 인터페이스 읽기를 시작할 수 없습니다", "cannot start reading the $what interface"))
            val slot = Slot(this, r, ByteBuffer.allocate(readSize))
            r.clientData = slot
            slots.add(slot)
            queue(slot)
        }
    }

    private fun queue(slot: Slot) {
        slot.buf.clear()
        if (!slot.request.queue(slot.buf)) fail(tr("USB 읽기 요청 실패", "USB read request failed"))
    }

    /** Called on the reaper thread when one of this pipe's IN requests finished (in order). */
    internal fun completed(r: UsbRequest) {
        val slot = r.clientData as? Slot ?: return
        // a request is freed only here, after the reaper got it back (closing it while still
        // queued would free memory the kernel is about to write to)
        if (closed) { runCatching { r.close() }; return }
        if (failure != null) return
        val n = slot.buf.position()
        if (n > 0) {
            val b = ByteArray(n)
            slot.buf.flip(); slot.buf.get(b)
            received.put(b)
        }
        queue(slot)   // at once: requests stay waiting for the goggles
    }

    internal fun fail(why: String) {
        if (failure == null) failure = why
        received.offer(ByteArray(0))   // wake recv()
    }

    /**
     * Writes in 16 KiB transfers. One bulkTransfer makes the kernel allocate one contiguous buffer
     * of the whole length: a key frame of several hundred KiB in one piece failed at once
     * (no memory in one piece) as soon as the system got busy, e.g. another window coming to the
     * front. The goggles read a byte stream, so the pieces join up; a zero-length packet still
     * ends a message that is a multiple of the packet size.
     */
    override fun send(data: ByteArray) = synchronized(sendLock) {
        var off = 0
        while (off < data.size) {
            check()
            val n = minOf(CHUNK, data.size - off)
            off += transfer(data, off, n)
        }
        if (data.isNotEmpty() && data.size % packet == 0) conn.bulkTransfer(epOut, ByteArray(0), 0, 1000)
        Unit
    }

    /**
     * One piece. A transfer refused at once (in a few ms: nothing was sent, the kernel could not
     * set it up) is tried again; one that ran into the timeout means the goggles stopped reading.
     */
    private fun transfer(data: ByteArray, off: Int, n: Int): Int {
        var refused = 0
        while (true) {
            val t0 = System.nanoTime()
            // the bridge never stops reading a live client (it drops frames instead), so a write
            // that waits 2 s means the session is gone: fail fast and let the cast reconnect
            val r = conn.bulkTransfer(epOut, data, off, n, 2000)
            if (r > 0) return r
            val ms = (System.nanoTime() - t0) / 1_000_000
            if (ms < 50 && ++refused <= 20) {
                Thread.sleep(5L * refused)
                check()
                continue
            }
            throw IOException(if (ms < 50) tr("USB 쓰기 실패 ($what): Android가 전송을 계속 거부함 (${refused}회)", "USB write failed ($what): Android kept refusing the transfer (${refused} times)")
                              else tr("USB 쓰기 실패 ($what): ${ms} ms 동안 고글이 받지 않음, 다시 연결합니다", "USB write failed ($what): the goggles took nothing for ${ms} ms, reconnecting"))
        }
    }

    private fun check() {
        if (closed || dev.detached) throw IOException(tr("USB 연결이 닫혔습니다", "USB connection closed"))
        failure?.let { throw IOException(it) }
    }

    override fun recv(): ByteArray {
        while (true) {
            check()
            val b = received.poll(250, TimeUnit.MILLISECONDS) ?: continue
            if (b.isNotEmpty()) return b
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        received.offer(ByteArray(0))
        slots.forEach { runCatching { it.request.cancel() } }   // the reaper gets them back cancelled and frees them
        runCatching { conn.releaseInterface(iface) }
        released(this)
    }
}
