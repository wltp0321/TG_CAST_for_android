// SPDX-License-Identifier: AGPL-3.0-or-later
// The app's control link (protocol V2) against the goggles' own code, both built for this machine
// from tinkerglass's source: core.link (device/core/link, host build, `--socket` as a host runs it
// over ADB; bridged to TCP with socat) and the PC Display bridge (null decoder). The app's client
// does the handshake, reads status, settings, the manifest and a file, then opens the bridge's
// stream through the link and streams video into it, as the cast does over USB.
//
//   LINK_BIN    tinkerglass_link built with buildHostLink (device/runtime/tgd/test/hostbuild.ts)
//   HOST_BRIDGE pcdisplay_bridge_host (mods/pcdisplay/bridge/tests/run.sh)
// Without them (or without socat) the test is skipped.
package org.tgcast.android

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.tgcast.android.bridge.BridgeSession
import org.tgcast.android.bridge.Ep
import org.tgcast.android.link.ControlLink
import org.tgcast.android.link.LinkException
import org.tgcast.android.link.Role
import java.io.File
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class LinkInteropTest {
    private val procs = ArrayList<Process>()
    private lateinit var root: File

    @After fun cleanup() {
        procs.forEach { it.destroyForcibly() }
        if (::root.isInitialized) root.deleteRecursively()
    }

    private fun bin(env: String): String {
        val p = System.getenv(env)
        assumeTrue("$env not set: skipped", p != null && File(p).canExecute())
        return p!!
    }

    private val manifest = """{"schema":3,"id":"sounds","name":"Sounds","config":{"volume":{"type":"int","label":"Buzzer volume","default":50,"min":10,"max":200,"step":10,"unit":"%","live":true,"help":"Loudness"}}}"""

    /** An installed version as core.link's own tests lay it out (device/core/link/test/link.test.ts makeRoot). */
    private fun makeRoot(): File {
        val r = Files.createTempDirectory("tglink").toFile().canonicalFile
        val ver = File(r, "vendor/tinkerglass/v1-test").apply { mkdirs() }
        File(ver, "menu").writeText("pcdisplay.app\t100\tPC Display\t\t\tmods/pcdisplay/bin/app\t-b\n")
        File(ver, "settings").writeText("tinkerglass-settings\t1\nmod\tsounds\tSounds\nint\tsounds\tvolume\t50\tBuzzer volume\t10|200|10|%\nlive\tsounds\tvolume\n")
        File(ver, "manifests").mkdirs(); File(ver, "manifests/sounds.json").writeText(manifest)
        Files.createSymbolicLink(File(r, "vendor/tinkerglass/current").toPath(), File("v1-test").toPath())
        val run = File(r, "data/tinkerglass/run")
        listOf("menu", "link", "pcdisplay").forEach { File(run, it).mkdirs() }
        listOf("log", "config", "state").forEach { File(r, "data/tinkerglass/$it").mkdirs() }
        File(r, "data/tinkerglass/log/tinkerglass.log").writeText("2026-12-26T12:00:00.000Z I tgd[1] boot: test\nsecond line\n")
        File(run, "session").writeText("mode=boot tgd=1 ui=2 started=3 healthy=1 dir=v1-test\n")
        // a permissive kernel as the fake /dev/mem shows it (hostbuild.ts fakeMem, MEM_B)
        File(r, "dev").mkdirs()
        RandomAccessFile(File(r, "dev/mem"), "rw").use { f ->
            f.setLength(0x1800000); f.seek(0x17e6888); f.write(byteArrayOf(0, 0, 0, 1))
        }
        return r
    }

    private fun freePort() = ServerSocket(0).use { it.localPort }

    /** core.link --socket, then socat from TCP to its abstract socket. */
    private fun startLink(link: String): Int {
        val name = "tg-app-test-${System.nanoTime()}"
        val pb = ProcessBuilder(link, "--socket", name).redirectErrorStream(true)
        pb.environment()["TG_ROOT"] = root.path
        val p = pb.start().also { procs.add(it) }   // its stdin stays open: the ADB shell
        val out = p.inputStream.bufferedReader()
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            val line = out.readLine() ?: break
            if (line.contains("listening $name")) {
                Thread { runCatching { while (out.readLine() != null) {} } }.apply { isDaemon = true; start() }
                val port = freePort()
                ProcessBuilder("socat", "TCP-LISTEN:$port,bind=127.0.0.1,reuseaddr,fork", "ABSTRACT-CONNECT:$name")
                    .redirectErrorStream(true).start().also { procs.add(it) }
                // wait for socat's listener without connecting (a probe would be a client of core.link)
                repeat(100) {
                    if (File("/proc/net/tcp").readText().contains(":%04X 00000000:0000 0A".format(port))) return port
                    Thread.sleep(50)
                }
                error("socat did not listen")
            }
        }
        error("core.link did not start")
    }

    @Test fun appTalksToCoreLinkAndStreamsToTheBridge() {
        val link = bin("LINK_BIN")
        val bridge = bin("HOST_BRIDGE")
        assumeTrue("socat missing: skipped", File("/usr/bin/socat").canExecute())
        root = makeRoot()

        // the socat connection is the server's one client; it serves it like a link interface
        val port = startLink(link)
        // socat connects to the server only when we connect, once: one TCP connection for the test
        val events = ArrayList<String>()
        val l = ControlLink(TcpPipe("127.0.0.1", port)) { synchronized(events) { events.add(it.toString()) } }
        val w = l.hello(Role.WEB_APP, "tgcast-android test")
        assertEquals(2, w.protocol)
        println("interop: Welcome protocol ${w.protocol} version '${w.version}'")

        val st = l.status()
        println("interop: status version='${st.version}' apps=${st.apps} session=${st.tgd.sessionRunning} healthy=${st.healthy}")

        val cfg = l.getConfig("sounds")
        assertEquals("50", cfg.single().values.single { it.key == "volume" }.value)
        assertEquals(manifest, l.manifest("sounds"))
        val logTail = String(l.readTail(File(root, "data/tinkerglass/log/tinkerglass.log").path, 8192)!!)
        assertTrue(logTail, logTail.contains("second line"))
        val err = runCatching { l.manifest("nope") }.exceptionOrNull()
        assertTrue("$err", err is LinkException)

        // the bridge as core.menu would start it for a Launch: its run dir under the run root
        val run = File(root, "data/tinkerglass/run")
        val pb = ProcessBuilder(bridge, "-N", "-H", "-1").redirectErrorStream(true)
            .redirectOutput(File(run, "pcdisplay/bridge.out"))
        pb.environment()["TG_RUN_ROOT"] = run.path
        pb.environment()["TG_RUN_DIR"] = File(run, "pcdisplay").path
        val bp = pb.start().also { procs.add(it) }
        val sock = File(run, "pcdisplay/stream.sock")
        val ready = File(run, "pcdisplay/ready")   // the bridge writes its pid there once it listens
        repeat(100) { if (!(sock.exists() && ready.exists())) Thread.sleep(50) }
        assertTrue("bridge did not listen: " + runCatching { File(run, "pcdisplay/bridge.out").readText() }.getOrDefault(""), sock.exists())
        val pid = Regex("\\d+").find(ready.readText())!!.value.toInt()

        // a stream to that very process, through the link, as the cast opens it after its Launch
        val stream = l.openStream("pcdisplay", pid)
        println("interop: stream channel ${stream.channel} to bridge pid $pid")
        val s = BridgeSession(stream, Ep.CODEC_H264)
        s.start()
        assertEquals(Ep.VERSION, s.info!!.version)
        val au = byteArrayOf(0, 0, 0, 1, 0x65) + ByteArray(30000) { 7 }   // larger than one stream frame
        var accepted = 0
        for (i in 0 until 60) { if (s.sendVideo(BridgeSession.nowUs(), i % 30 == 0, au)) accepted++; Thread.sleep(16) }
        Thread.sleep(1500)
        val stats = s.stats()
        assertTrue("accepted $accepted", accepted > 40)
        assertTrue("frames came back through the link: ${stats.sendToShownP50Ms}", stats.sendToShownP50Ms != null)
        s.stop()
        assertTrue("bridge still running after Quit", bp.waitFor(5, TimeUnit.SECONDS))
        println("interop: accepted=$accepted sent=${stats.sent} p50=${"%.2f".format(stats.sendToShownP50Ms)} ms bridge exit=${bp.exitValue()}")

        // the link survives the stream's end and still answers
        assertEquals("50", l.getConfig("sounds").single().values.single { it.key == "volume" }.value)
        l.close()
        println("interop: events $events")
    }
}
