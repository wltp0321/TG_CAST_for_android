// SPDX-License-Identifier: AGPL-3.0-or-later
// A mod's settings as its mod.json describes them (the "config" object; tinkerglass
// contract/mod.schema.json, configField), from GetManifest. Values are the stored form the
// control link uses: bool "1"/"0", int in decimal, enum the option, string as is.
package org.tgcast.android.link

import org.json.JSONArray
import org.json.JSONObject

data class SchemaField(
    val key: String,
    val type: String,             // bool | int | enum | string
    val label: String,
    val defaultValue: String,
    val options: List<String>,
    val min: Int,
    val max: Int,
    val step: Int,
    val unit: String,
    val live: Boolean,
    val secret: Boolean,
    val help: String,
    /** Shown only while each named setting holds one of these stored values. */
    val whenValues: Map<String, List<String>>,
)

data class ModSchema(val mod: String, val name: String, val fields: List<SchemaField>) {
    /** The fields to show for these current values (stored, edited or default). */
    fun visible(value: (SchemaField) -> String): List<SchemaField> {
        val byKey = fields.associateBy { it.key }
        return fields.filter { f ->
            f.whenValues.all { (k, allowed) -> byKey[k]?.let { allowed.contains(value(it)) } ?: true }
        }
    }
}

object ManifestSettings {
    /** A JSON value in the stored form. */
    private fun stored(v: Any?): String = when (v) {
        null, JSONObject.NULL -> ""
        is Boolean -> if (v) "1" else "0"
        is Int, is Long -> v.toString()
        is Double -> if (v == Math.floor(v)) v.toLong().toString() else v.toString()
        is Number -> v.toLong().toString()
        else -> v.toString()
    }

    fun parse(mod: String, json: String): ModSchema {
        val m = JSONObject(json)
        val cfg = m.optJSONObject("config")
        val fields = ArrayList<SchemaField>()
        if (cfg != null) {
            for (key in cfg.keys()) {
                val f = cfg.optJSONObject(key) ?: continue
                val opts = f.optJSONArray("options")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                val whenValues = LinkedHashMap<String, List<String>>()
                f.optJSONObject("when")?.let { w ->
                    for (k in w.keys()) {
                        val v = w.opt(k)
                        whenValues[k] = if (v is JSONArray) (0 until v.length()).map { stored(v.opt(it)) } else listOf(stored(v))
                    }
                }
                fields.add(SchemaField(
                    key = key,
                    type = f.optString("type", "string"),
                    label = f.optString("label", key),
                    defaultValue = stored(f.opt("default")),
                    options = opts,
                    min = f.optInt("min", 0),
                    max = f.optInt("max", 100),
                    step = f.optInt("step", 1).coerceAtLeast(1),
                    unit = f.optString("unit", ""),
                    live = f.optBoolean("live", false),
                    secret = f.optBoolean("secret", false),
                    help = f.optString("help", ""),
                    whenValues = whenValues,
                ))
            }
        }
        return ModSchema(mod, m.optString("name", mod), fields)
    }
}
