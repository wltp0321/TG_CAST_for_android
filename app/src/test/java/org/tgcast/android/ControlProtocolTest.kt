// SPDX-License-Identifier: AGPL-3.0-or-later
// The hand-written control protocol V2 against golden vectors from tinkerglass's own ts-proto
// code (tools/control-vectors.ts → src/test/resources/control-vectors.json): byte-equal encoding
// of every request this app sends, and decoding of every answer and event it reads; and the
// link's frames with their channels.
package org.tgcast.android

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tgcast.android.link.AppEntry
import org.tgcast.android.link.ClientMessages
import org.tgcast.android.link.Code
import org.tgcast.android.link.FrameReader
import org.tgcast.android.link.LinkEvent
import org.tgcast.android.link.LinkFrame
import org.tgcast.android.link.PowerAction
import org.tgcast.android.link.RequestBody
import org.tgcast.android.link.ResponseBody
import org.tgcast.android.link.Role
import org.tgcast.android.link.ServerMessage
import org.tgcast.android.link.ServerMessages
import org.tgcast.android.link.SessionMode
import org.tgcast.android.link.Setting
import org.tgcast.android.link.Topic

class ControlProtocolTest {
    private val json: String = javaClass.getResource("/control-vectors.json")!!.readText()

    /** "name": "hex" from one section of the vectors file (flat JSON, no library needed). */
    private fun vectors(section: String): Map<String, ByteArray> {
        val body = json.substringAfter("\"$section\": {").substringBefore("}")
        return Regex("\"(\\w+)\":\\s*\"([0-9a-f]*)\"").findAll(body).associate { m ->
            m.groupValues[1] to m.groupValues[2].chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        }
    }

    private val client = vectors("client")
    private val server = vectors("server")

    @Test fun encodesLikeTinkerglass() {
        val mine = mapOf(
            "hello" to ClientMessages.hello(Role.WEB_APP, "tgcast-android 0.3.0"),
            "subscribe" to ClientMessages.subscribe(listOf(Topic.STATUS, Topic.CONFIG)),
            "launch" to ClientMessages.request(7, RequestBody.Launch("pcdisplay", listOf("-1"), true, 15000)),
            "status" to ClientMessages.request(1, RequestBody.GetStatus),
            "getConfig" to ClientMessages.request(2, RequestBody.GetConfig("sounds")),
            "setConfig" to ClientMessages.request(3, RequestBody.SetConfig("sounds", listOf(Setting("volume", "30"), Setting("sound", "Wood")), true)),
            "readFileTail" to ClientMessages.request(4, RequestBody.ReadFile("/data/tinkerglass/log/tinkerglass.log", -8192, 12288)),
            "writeFile" to ClientMessages.request(5, RequestBody.WriteFile("/data/tinkerglass/tmp/a.bin", 0, byteArrayOf(1, 2, 3), true)),
            "diskUsage" to ClientMessages.request(6, RequestBody.GetDiskUsage),
            "reload" to ClientMessages.request(8, RequestBody.Reload),
            "manifest" to ClientMessages.request(9, RequestBody.GetManifest("sounds")),
            "power" to ClientMessages.request(10, RequestBody.Power(PowerAction.REBOOT)),
            "streamOpen" to ClientMessages.request(11, RequestBody.StreamOpen("pcdisplay", 4242)),
            "streamClose" to ClientMessages.request(12, RequestBody.StreamClose(3)),
        )
        assertEquals(client.keys, mine.keys)
        for ((name, bytes) in mine) assertArrayEquals(name, client[name], bytes)
    }

    private fun resp(name: String) = (ServerMessages.decode(server[name]!!) as ServerMessage.R).v
    private fun event(name: String) = (ServerMessages.decode(server[name]!!) as ServerMessage.E).v

    @Test fun decodesTinkerglassAnswers() {
        val w = (ServerMessages.decode(server["welcome"]!!) as ServerMessage.W).v
        assertEquals(2, w.protocol); assertEquals("0.6.0-dev-965db8e", w.version)
        assertEquals(1, (ServerMessages.decode(server["welcomeV1"]!!) as ServerMessage.W).v.protocol)

        val st = (resp("status").body as ResponseBody.StatusR).v
        assertEquals("0.6.0", st.version); assertEquals(1766786400000L, st.nowMs)
        assertEquals(listOf(AppEntry("pcdisplay.app", "PC Display", 1234, true), AppEntry("screencast.app", "Screen Cast", 0, false)), st.apps)
        val t = st.tgd
        assertTrue(t.installed); assertEquals("0.6.0", t.version); assertTrue(t.bootStart); assertTrue(t.usbActive)
        assertEquals(listOf("core.menu" to true, "pcdisplay" to false), t.mods.map { it.id to it.core })
        assertEquals(87, t.batterySoc); assertTrue(t.charging); assertEquals(31.2, t.batteryTempC!!, 1e-9)
        assertTrue(t.sessionRunning); assertEquals(SessionMode.BOOT, t.sessionMode); assertTrue(st.healthy)
        assertEquals(1766786000000L, t.sessionStartedMs)

        assertEquals(4242, (resp("launch").body as ResponseBody.LaunchR).v.pid)
        assertEquals(Setting("volume", "30"), (resp("config").body as ResponseBody.ConfigR).mods[0].values[0])
        assertTrue((resp("configSet").body as ResponseBody.ConfigSetR).v.let { it.reloadNeeded && it.reloading })

        val f = (resp("file").body as ResponseBody.FileR).v
        assertTrue(f.exists); assertEquals(300000L, f.size); assertEquals(291808L, f.offset); assertEquals("hi", String(f.data))
        resp("notFound").let { assertEquals(Code.NOT_FOUND, it.code); assertEquals("no such file", it.message); assertEquals(null, it.body) }
        resp("busy").let { assertEquals(Code.BUSY, it.code) }

        (resp("manifest").body as ResponseBody.ManifestR).let { assertEquals("sounds", it.mod); assertEquals("{\"id\":\"sounds\",\"name\":\"Sounds\"}", it.json) }
        val m = (resp("disk").body as ResponseBody.DiskUsageR).mounts.single()
        assertEquals("/data", m.path); assertEquals(4000000L, m.totalKb); assertEquals(1000000L, m.usedKb); assertEquals(3000000L, m.availKb)
        assertEquals(1, (resp("streamOpened").body as ResponseBody.StreamOpenedR).channel)

        assertEquals(LinkEvent.ConfigChanged("network"), event("eventConfig"))
        assertEquals(LinkEvent.StatusChanged, event("eventStatus"))
        assertEquals(LinkEvent.Closing("session ends"), event("eventClosing"))
        assertEquals(LinkEvent.StreamClosed(1, "the mod stopped reading"), event("eventStreamClosed"))
    }

    @Test fun framesCarryTheirChannel() {
        val a = LinkFrame.frame(byteArrayOf(1, 2, 3))
        val big = ByteArray(40000) { it.toByte() }
        val s = LinkFrame.frame(big, channel = 7)
        assertEquals(7, s[2].toInt()); assertEquals(0, s[3].toInt())
        val r = FrameReader()
        assertEquals(0, r.push(a.copyOfRange(0, 5)).size)
        val got = r.push(a.copyOfRange(5, a.size) + s.copyOfRange(0, 20000)) + r.push(s.copyOfRange(20000, s.size))
        assertEquals(listOf(0, 7), got.map { it.channel })
        assertArrayEquals(byteArrayOf(1, 2, 3), got[0].payload); assertArrayEquals(big, got[1].payload)
        // a frame of another version, or with a nonzero byte 3, is dropped; the next transfer starts clean
        assertEquals(0, r.push(LinkFrame.frame(byteArrayOf(9)).also { it[1] = 2 }).size)
        assertEquals(0, r.push(LinkFrame.frame(byteArrayOf(9)).also { it[3] = 1 }).size)
        assertEquals(1, r.push(a).size)
        // control messages stay within 16 KiB; stream frames may carry up to 64 KiB
        assertTrue(runCatching { LinkFrame.frame(ByteArray(16385)) }.isFailure)
        assertTrue(runCatching { LinkFrame.frame(ByteArray(65536), channel = 1) }.isSuccess)
    }
}
