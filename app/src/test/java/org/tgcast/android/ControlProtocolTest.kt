// SPDX-License-Identifier: AGPL-3.0-or-later
// The hand-written control protocol against golden vectors from tinkerglass's own ts-proto code
// (tools/control-vectors.ts → src/test/resources/control-vectors.json): byte-equal encoding of
// every request this app sends, and decoding of every answer it reads.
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
            "hello" to ClientMessages.hello(Role.PC_APP, "tgcast-android 0.1.0"),
            "subscribe" to ClientMessages.subscribe(listOf(Topic.STATUS, Topic.CONFIG)),
            "launch" to ClientMessages.request(7, RequestBody.Launch("pcdisplay.0", listOf("-1"), true, 30000)),
            "status" to ClientMessages.request(1, RequestBody.GetStatus),
            "getConfig" to ClientMessages.request(2, RequestBody.GetConfig("sounds")),
            "setConfig" to ClientMessages.request(3, RequestBody.SetConfig("sounds", listOf(Setting("volume", "30"), Setting("click", "wood")), true)),
            "readFileTail" to ClientMessages.request(4, RequestBody.ReadFile("/data/tinkerglass/log/tinkerglass.log", -8192, 12288)),
            "writeFile" to ClientMessages.request(5, RequestBody.WriteFile("/data/tinkerglass/uploads/a.bin", 0, byteArrayOf(1, 2, 3), true)),
            "diskUsage" to ClientMessages.request(6, RequestBody.GetDiskUsage),
            "reload" to ClientMessages.request(8, RequestBody.Reload),
            "schema" to ClientMessages.request(9, RequestBody.GetSchema("network")),
            "power" to ClientMessages.request(10, RequestBody.Power(PowerAction.REBOOT)),
        )
        assertEquals(client.keys, mine.keys)
        for ((name, bytes) in mine) assertArrayEquals(name, client[name], bytes)
    }

    private fun resp(name: String) = (ServerMessages.decode(server[name]!!) as ServerMessage.R).v

    @Test fun decodesTinkerglassAnswers() {
        val w = (ServerMessages.decode(server["welcome"]!!) as ServerMessage.W).v
        assertEquals(1, w.protocol); assertEquals("0.5.0", w.version); assertEquals(1, w.iface)
        assertEquals(listOf(1, 2, 7), w.capabilities)

        val st = (resp("status").body as ResponseBody.StatusR).v
        assertEquals("boot", st.session); assertTrue(st.healthy); assertEquals("{\"ok\":true}", st.tgd)
        assertEquals(listOf(AppEntry("pcdisplay.0", "PC Display", 1234, true), AppEntry("screencast.0", "Screen Cast", 0, false)), st.apps)

        val la = resp("launchAlready")
        assertEquals(Code.ALREADY_RUNNING, la.code); assertEquals("PC Display runs", la.message)
        assertEquals(99, (la.body as ResponseBody.LaunchR).v.pid)

        val cfg = (resp("config").body as ResponseBody.ConfigR).mods
        assertEquals("sounds", cfg[0].mod); assertEquals(Setting("volume", "30"), cfg[0].values[0])

        val cs = (resp("configSet").body as ResponseBody.ConfigSetR).v
        assertTrue(cs.reloadNeeded && cs.reloading)

        val f = (resp("file").body as ResponseBody.FileR).v
        assertTrue(f.exists); assertEquals(300000L, f.size); assertEquals(291808L, f.offset); assertEquals("hi", String(f.data))

        val nf = resp("notFound")
        assertEquals(Code.NOT_FOUND, nf.code); assertEquals("no such file", nf.message); assertEquals(null, nf.body)

        val sc = (resp("schema").body as ResponseBody.SchemaR).v
        assertEquals("Sounds", sc.name)
        assertEquals(-5, sc.fields[0].min); assertEquals(100, sc.fields[0].max); assertEquals("%", sc.fields[0].unit); assertTrue(sc.fields[0].live)
        assertEquals(listOf("soft", "wood", "off"), sc.fields[1].options); assertEquals("soft", sc.fields[1].defaultValue)

        assertEquals("Filesystem 1K-blocks\n/data 100 50", (resp("disk").body as ResponseBody.DiskUsageR).df)

        assertEquals(LinkEvent.ConfigChanged("network"), (ServerMessages.decode(server["eventConfig"]!!) as ServerMessage.E).v)
        assertEquals(LinkEvent.StatusChanged, (ServerMessages.decode(server["eventStatus"]!!) as ServerMessage.E).v)
        assertEquals(LinkEvent.Closing("session ends"), (ServerMessages.decode(server["eventClosing"]!!) as ServerMessage.E).v)
    }

    @Test fun framesJoinAcrossTransfersAndDropGarbage() {
        val a = LinkFrame.frame(byteArrayOf(1, 2, 3))
        val b = LinkFrame.frame(ByteArray(600) { it.toByte() })
        val r = FrameReader()
        assertEquals(0, r.push(a.copyOfRange(0, 5)).size)
        val got = r.push(a.copyOfRange(5, a.size) + b)
        assertEquals(2, got.size); assertArrayEquals(byteArrayOf(1, 2, 3), got[0]); assertEquals(600, got[1].size)
        // a frame of another version is dropped, the next transfer starts clean
        val bad = LinkFrame.frame(byteArrayOf(9)).also { it[1] = 2 }
        assertEquals(0, r.push(bad).size)
        assertEquals(1, r.push(a).size)
    }
}
