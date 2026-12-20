// SPDX-License-Identifier: AGPL-3.0-or-later
// Minimal protobuf wire format (proto3) for the two schemas this app speaks: tinkerglass's control
// protocol and eyepiece-pc's bridge protocol. Hand-written like the web app's PC Display panel
// (mods/pcdisplay/web/wire.ts) so the app needs no protobuf runtime or code generator; the unit
// tests check it against vectors produced by tinkerglass's own ts-proto code.
package org.tgcast.android.proto

import java.io.ByteArrayOutputStream

class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun varint(value: Long): ProtoWriter {
        var v = value
        while (v and 0x7fL.inv() != 0L) {
            out.write(((v and 0x7f) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
        return this
    }

    fun tag(field: Int, wire: Int) = varint((field.toLong() shl 3) or wire.toLong())

    /** proto3 scalar: zero is absent. Negative int64 values take ten bytes (two's complement). */
    fun int(field: Int, v: Long): ProtoWriter = if (v == 0L) this else tag(field, 0).varint(v)
    fun int(field: Int, v: Int): ProtoWriter = int(field, v.toLong())
    fun uint(field: Int, v: Int): ProtoWriter = int(field, v.toLong() and 0xffffffffL)
    fun bool(field: Int, v: Boolean): ProtoWriter = if (!v) this else tag(field, 0).varint(1)
    fun string(field: Int, v: String): ProtoWriter = if (v.isEmpty()) this else bytes(field, v.toByteArray(Charsets.UTF_8))
    fun bytes(field: Int, v: ByteArray): ProtoWriter = if (v.isEmpty()) this else rawBytes(field, v)

    /** Length-delimited bytes written even when empty: oneof members and repeated entries. */
    fun rawBytes(field: Int, v: ByteArray): ProtoWriter {
        tag(field, 2).varint(v.size.toLong())
        out.write(v)
        return this
    }

    /** A submessage; always written (an empty oneof member such as GetStatus{} must be present). */
    fun message(field: Int, w: ProtoWriter): ProtoWriter = rawBytes(field, w.finish())

    fun repeatedString(field: Int, vs: List<String>): ProtoWriter {
        vs.forEach { rawBytes(field, it.toByteArray(Charsets.UTF_8)) }
        return this
    }

    /** proto3 packs repeated scalars. */
    fun packedVarints(field: Int, vs: List<Int>): ProtoWriter {
        if (vs.isEmpty()) return this
        val p = ProtoWriter()
        vs.forEach { p.varint(it.toLong()) }
        return rawBytes(field, p.finish())
    }

    fun finish(): ByteArray = out.toByteArray()
}

class ProtoException(msg: String) : Exception(msg)

/** One decoded message: every value of every field, in order (repeated fields keep all). */
class ProtoFields private constructor(private val m: Map<Int, List<Any>>) {
    fun has(field: Int) = m.containsKey(field)
    fun long(field: Int): Long = (m[field]?.lastOrNull() as? Long) ?: 0L
    fun int(field: Int): Int = long(field).toInt()
    fun uint(field: Int): Long = long(field) and 0xffffffffL
    fun bool(field: Int): Boolean = long(field) != 0L
    fun bytes(field: Int): ByteArray = (m[field]?.lastOrNull() as? ByteArray) ?: ByteArray(0)
    fun string(field: Int): String = String(bytes(field), Charsets.UTF_8)
    fun message(field: Int): ProtoFields? = (m[field]?.lastOrNull() as? ByteArray)?.let { parse(it) }
    fun messages(field: Int): List<ProtoFields> = m[field].orEmpty().filterIsInstance<ByteArray>().map { parse(it) }
    fun strings(field: Int): List<String> = m[field].orEmpty().filterIsInstance<ByteArray>().map { String(it, Charsets.UTF_8) }
    fun float(field: Int): Float = Float.fromBits(long(field).toInt())

    /** Repeated varints, packed or not. */
    fun varints(field: Int): List<Long> = m[field].orEmpty().flatMap { v ->
        when (v) {
            is Long -> listOf(v)
            is ByteArray -> Reader(v).let { r -> buildList { while (!r.done) add(r.varint()) } }
            else -> emptyList()
        }
    }

    /** The field numbers present, in first-seen order (oneof dispatch). */
    val fields: Set<Int> get() = m.keys

    private class Reader(val b: ByteArray) {
        var i = 0
        val done get() = i >= b.size
        fun varint(): Long {
            var v = 0L
            var shift = 0
            while (true) {
                if (i >= b.size) throw ProtoException("truncated varint")
                val byte = b[i++].toInt() and 0xff
                if (shift < 64) v = v or ((byte and 0x7f).toLong() shl shift)
                if (byte and 0x80 == 0) return v
                shift += 7
                if (shift > 70) throw ProtoException("varint too long")
            }
        }
        fun fixed(n: Int): Long {
            if (i + n > b.size) throw ProtoException("truncated fixed$n")
            var v = 0L
            for (k in 0 until n) v = v or ((b[i + k].toLong() and 0xff) shl (8 * k))
            i += n
            return v
        }
        fun take(n: Int): ByteArray {
            if (n < 0 || i + n > b.size) throw ProtoException("truncated bytes")
            return b.copyOfRange(i, i + n).also { i += n }
        }
    }

    companion object {
        fun parse(b: ByteArray): ProtoFields {
            val m = LinkedHashMap<Int, MutableList<Any>>()
            val r = Reader(b)
            while (!r.done) {
                val key = r.varint()
                val field = (key ushr 3).toInt()
                if (field <= 0) throw ProtoException("bad field number")
                val v: Any = when ((key and 7).toInt()) {
                    0 -> r.varint()
                    1 -> r.fixed(8)
                    2 -> r.take(r.varint().toInt())
                    5 -> r.fixed(4)
                    else -> throw ProtoException("unsupported wire type ${key and 7}")
                }
                m.getOrPut(field) { mutableListOf() }.add(v)
            }
            return ProtoFields(m)
        }
    }
}
