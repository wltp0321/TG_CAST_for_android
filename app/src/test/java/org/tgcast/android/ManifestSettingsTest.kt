// SPDX-License-Identifier: AGPL-3.0-or-later
// Settings from a mod.json as GetManifest returns it (compact JSON): types, stored defaults,
// ranges, help, secret, and "when" (a field shown only while other settings hold given values).
// Robolectric for Android's org.json.
package org.tgcast.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.tgcast.android.link.ManifestSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ManifestSettingsTest {
    // shaped like tinkerglass's network mod: a mode, and fields that only matter in one mode
    private val json = """{"schema":3,"id":"network","name":"Network","config":{
        "mode":{"type":"enum","label":"Mode","default":"hotspot","options":["off","hotspot","client"],"help":"How the goggles join"},
        "ssid":{"type":"string","label":"Network name","default":"","when":{"mode":"client"}},
        "psk":{"type":"string","label":"Password","default":"","secret":true,"when":{"mode":["client","hotspot"]}},
        "channel":{"type":"int","label":"Channel","default":36,"min":36,"max":48,"step":4,"live":true},
        "fast":{"type":"bool","label":"Fast","default":true},
        "boost":{"type":"bool","label":"Boost","default":false,"when":{"fast":true}}}}"""

    @Test fun parsesFields() {
        val s = ManifestSettings.parse("network", json)
        assertEquals("Network", s.name)
        assertEquals(listOf("mode", "ssid", "psk", "channel", "fast", "boost"), s.fields.map { it.key })   // mod.json order
        val byKey = s.fields.associateBy { it.key }
        byKey["mode"]!!.let { assertEquals("enum", it.type); assertEquals("hotspot", it.defaultValue); assertEquals(3, it.options.size); assertEquals("How the goggles join", it.help) }
        byKey["channel"]!!.let { assertEquals("36", it.defaultValue); assertEquals(36, it.min); assertEquals(48, it.max); assertEquals(4, it.step); assertTrue(it.live) }
        assertEquals("1", byKey["fast"]!!.defaultValue)      // stored form of a JSON true
        assertTrue(byKey["psk"]!!.secret)
        assertEquals(mapOf("fast" to listOf("1")), byKey["boost"]!!.whenValues)
    }

    @Test fun whenHidesFields() {
        val s = ManifestSettings.parse("network", json)
        fun shown(values: Map<String, String>) = s.visible { f -> values[f.key] ?: f.defaultValue }.map { it.key }
        assertEquals(listOf("mode", "psk", "channel", "fast", "boost"), shown(emptyMap()))           // hotspot, fast on
        assertEquals(listOf("mode", "ssid", "psk", "channel", "fast", "boost"), shown(mapOf("mode" to "client")))
        assertEquals(listOf("mode", "channel", "fast"), shown(mapOf("mode" to "off", "fast" to "0")))
    }

    @Test fun modWithoutSettings() {
        assertEquals(0, ManifestSettings.parse("quick", """{"id":"quick","name":"Quick","future":{"x":[1,2]}}""").fields.size)
    }
}
