// SPDX-License-Identifier: AGPL-3.0-or-later
// The streaming protocol against the goggles' own PC Display bridge, built for the host with its
// null decoder (tinkerglass mods/pcdisplay/bridge/build.sh → pcdisplay_bridge_host). Set
// HOST_BRIDGE to that binary; without it the test is skipped. The bridge is started like a PC
// session bridge (-1: exits after the client's Quit), without head tracking hardware (-H).
package org.tgcast.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.tgcast.android.bridge.BridgeException
import org.tgcast.android.bridge.BridgeSession
import org.tgcast.android.bridge.Ep
import org.tgcast.android.bridge.EyepieceWire
import org.tgcast.android.bridge.Incoming
import org.tgcast.android.bridge.RecordReader
import org.tgcast.android.link.Pipe
import java.io.File
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** A TCP socket as a Pipe (the bridge's -p test listener). */
class TcpPipe(host: String, port: Int) : Pipe {
    private val s = Socket(host, port).apply { tcpNoDelay = true }
    private val buf = ByteArray(65536)
    override fun send(data: ByteArray) { s.getOutputStream().write(data); s.getOutputStream().flush() }
    override fun recv(): ByteArray {
        val n = s.getInputStream().read(buf)
        if (n < 0) throw java.io.IOException("closed by the bridge")
        return buf.copyOf(n)
    }
    override fun close() = s.close()
}

class BridgeSessionTest {
    private fun startBridge(vararg extra: String): Pair<Process, Int> {
        val bin = System.getenv("HOST_BRIDGE")
        assumeTrue("HOST_BRIDGE not set: skipped", bin != null && File(bin).canExecute())
        val run = Files.createTempDirectory("tgrun").toFile()
        val log = File(run, "bridge.log")
        val pb = ProcessBuilder(listOf(bin!!, "-N", "-H", "-1", "-p", "0") + extra)
            .redirectErrorStream(true).redirectOutput(log)
        pb.environment()["TG_RUN_DIR"] = run.path
        val p = pb.start()
        val re = Regex("listening on [0-9.]+:(\\d+)")
        repeat(100) {
            re.find(log.readText())?.let { return p to it.groupValues[1].toInt() }
            Thread.sleep(50)
        }
        p.destroy(); error("bridge did not listen: ${log.readText()}")
    }

    @Test fun recordsRoundTrip() {
        val r = RecordReader()
        val v = EyepieceWire.video(123456789L, Ep.CODEC_H264, true, ByteArray(70000) { 7 })
        val parts = r.push(v.copyOfRange(0, 3)) + r.push(v.copyOfRange(3, 40000)) + r.push(v.copyOfRange(40000, v.size))
        assertEquals(1, parts.size)
        // the bridge's own fields: decoding our video envelope must give tag 50 (video)
        assertTrue(EyepieceWire.decode(parts[0]) is Incoming.Unknown)
    }

    @Test fun streamsToTheRealBridge() {
        val (proc, port) = startBridge()
        try {
            val logs = mutableListOf<String>()
            val s = BridgeSession(TcpPipe("127.0.0.1", port), Ep.CODEC_H264, object : BridgeSession.Listener {
                override fun onLog(line: String) { synchronized(logs) { logs.add(line) } }
            })
            s.start()
            assertEquals(Ep.VERSION, s.info!!.version)
            // the null decoder reports every access unit back as a Frame (shown time, queue depth)
            val au = byteArrayOf(0, 0, 0, 1, 0x65, 1, 2, 3)
            var accepted = 0
            for (i in 0 until 60) {
                if (s.sendVideo(BridgeSession.nowUs(), i % 30 == 0, au)) accepted++
                Thread.sleep(16)
            }
            Thread.sleep(1500)   // pings and frame reports come back
            val st = s.stats()
            assertTrue("accepted $accepted", accepted > 40)
            assertTrue("sent ${st.sent}", st.sent >= accepted)
            assertTrue("latency estimate from Pong + Frame: ${st.sendToShownP50Ms}", st.sendToShownP50Ms != null)
            s.stop()
            // a -1 bridge exits after Quit: the goggles' UI would come back
            assertTrue("bridge still running after Quit", proc.waitFor(5, TimeUnit.SECONDS))
            println("bridge stream test: accepted=$accepted sent=${st.sent} p50=${"%.2f".format(st.sendToShownP50Ms)} ms exit=${proc.exitValue()}")
        } finally { proc.destroyForcibly() }
    }

    @Test fun refusesWhenBridgeSilent() {
        // a listener that never speaks: the handshake must fail with a reason, not hang
        val srv = java.net.ServerSocket(0)
        val t = Thread { runCatching { srv.accept().also { Thread.sleep(3000); it.close() } } }.apply { start() }
        val s = BridgeSession(TcpPipe("127.0.0.1", srv.localPort))
        val e = runCatching { s.start(timeoutMs = 800) }.exceptionOrNull()
        assertTrue("got $e", e is BridgeException)
        srv.close(); t.join(4000)
    }
}
