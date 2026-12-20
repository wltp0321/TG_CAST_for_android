// SPDX-License-Identifier: AGPL-3.0-or-later
// tinkerglass control protocol (tinkerglass: contract/tinkerglass-control.proto, PROTOCOL_V1).
// Field numbers are permanent there; only the messages this app uses are coded.
package org.tgcast.android.link

import org.tgcast.android.Lang
import org.tgcast.android.tr
import org.tgcast.android.proto.ProtoFields
import org.tgcast.android.proto.ProtoWriter

object Role { const val WEB_APP = 1; const val PC_APP = 2; const val CLI = 3 }
object Topic { const val STATUS = 1; const val CONFIG = 2 }
object PowerAction { const val REBOOT = 1; const val OFF = 2 }
object Capability {
    const val LAUNCH = 1; const val STATUS = 2; const val CONFIG = 3; const val FILES = 4
    const val EVENTS = 5; const val RELOAD = 6; const val SCHEMA = 7
}

/** Response codes (enum Code). */
object Code {
    const val OK = 0; const val UNKNOWN_REQUEST = 1; const val INVALID = 2; const val NOT_INSTALLED = 3
    const val NO_UI = 4; const val ALREADY_RUNNING = 5; const val FAILED = 6; const val TIMEOUT = 7
    const val DENIED = 8; const val NOT_FOUND = 9; const val IO = 10

    /** Korean explanation for a code, for the UI. */
    fun describe(code: Int): String = when (code) {
        OK -> tr("성공", "OK")
        UNKNOWN_REQUEST -> tr("고글의 tinkerglass 버전이 이 요청을 모릅니다 (모드 업데이트 필요)", "the goggles' tinkerglass does not know this request (update the mods)")
        INVALID -> tr("잘못된 요청", "invalid request")
        NOT_INSTALLED -> tr("해당 모드가 설치되어 있지 않습니다", "that mod is not installed")
        NO_UI -> tr("고글 메뉴가 요청을 받지 않았습니다 (고글 UI가 실행 중이 아님)", "the goggles' menu did not take the request (the goggles' UI is not running)")
        ALREADY_RUNNING -> tr("이미 실행 중", "already running")
        FAILED -> tr("앱이 시작되지 않았거나 시작 중 종료되었습니다", "the app did not start or exited while starting")
        TIMEOUT -> tr("앱이 제한 시간 안에 준비되지 않았습니다", "the app was not ready in time")
        DENIED -> tr("허용되지 않는 위치입니다", "location not allowed")
        NOT_FOUND -> tr("파일·모드·설정을 찾을 수 없습니다", "file, mod or setting not found")
        IO -> tr("고글이 읽기/쓰기를 하지 못했습니다", "the goggles could not read or write")
        else -> tr("알 수 없는 코드 $code", "unknown code $code")
    }
}

const val PROTOCOL_V1 = 1

// ---- client → goggles ----------------------------------------------------------------------

data class Setting(val key: String, val value: String)

sealed class RequestBody {
    data class Launch(val entry: String, val args: List<String> = emptyList(), val replace: Boolean = false, val readyTimeoutMs: Int = 0) : RequestBody()
    data object GetStatus : RequestBody()
    data class GetConfig(val mod: String = "") : RequestBody()
    data class SetConfig(val mod: String, val values: List<Setting>, val apply: Boolean) : RequestBody()
    data class ReadFile(val path: String, val offset: Long, val length: Int) : RequestBody()
    data class WriteFile(val path: String, val offset: Long, val data: ByteArray, val last: Boolean, val remove: Boolean = false) : RequestBody()
    data object GetDiskUsage : RequestBody()
    data object Reload : RequestBody()
    data class GetSchema(val mod: String) : RequestBody()
    data class Power(val action: Int) : RequestBody()
}

object ClientMessages {
    fun hello(role: Int, client: String, protocol: Int = PROTOCOL_V1): ByteArray =
        ProtoWriter().message(1, ProtoWriter().int(1, role).uint(2, protocol).string(3, client)).finish()

    fun subscribe(topics: List<Int>): ByteArray =
        ProtoWriter().message(3, ProtoWriter().packedVarints(1, topics)).finish()

    fun request(id: Int, body: RequestBody): ByteArray {
        val r = ProtoWriter().uint(1, id)
        when (body) {
            is RequestBody.Launch -> r.message(2, ProtoWriter().string(1, body.entry).repeatedString(2, body.args)
                .bool(3, body.replace).uint(4, body.readyTimeoutMs))
            RequestBody.GetStatus -> r.message(3, ProtoWriter())
            is RequestBody.GetConfig -> r.message(4, ProtoWriter().string(1, body.mod))
            is RequestBody.SetConfig -> r.message(5, ProtoWriter().string(1, body.mod).also { w ->
                body.values.forEach { s -> w.message(2, ProtoWriter().string(1, s.key).string(2, s.value)) }
            }.bool(3, body.apply))
            is RequestBody.ReadFile -> r.message(6, ProtoWriter().string(1, body.path).int(2, body.offset).uint(3, body.length))
            is RequestBody.WriteFile -> r.message(7, ProtoWriter().string(1, body.path).int(2, body.offset)
                .bytes(3, body.data).bool(4, body.last).bool(5, body.remove))
            RequestBody.GetDiskUsage -> r.message(8, ProtoWriter())
            RequestBody.Reload -> r.message(9, ProtoWriter())
            is RequestBody.GetSchema -> r.message(10, ProtoWriter().string(1, body.mod))
            is RequestBody.Power -> r.message(11, ProtoWriter().int(1, body.action))
        }
        return ProtoWriter().message(2, r).finish()
    }
}

// ---- goggles → client ----------------------------------------------------------------------

data class Welcome(val protocol: Int, val version: String, val iface: Int, val capabilities: List<Int>)
data class Launched(val pid: Int, val ready: Boolean)
data class AppEntry(val entry: String, val label: String, val pid: Int, val ready: Boolean)
data class Status(val version: String, val session: String, val healthy: Boolean, val apps: List<AppEntry>, val tgd: String)
data class ModConfig(val mod: String, val values: List<Setting>)
data class ConfigSet(val values: List<Setting>, val reloadNeeded: Boolean, val reloading: Boolean)
data class FileData(val exists: Boolean, val size: Long, val offset: Long, val data: ByteArray)
data class SchemaField(
    val key: String, val type: String, val label: String, val defaultValue: String, val options: List<String>,
    val min: Int, val max: Int, val step: Int, val unit: String, val live: Boolean,
)
data class ModSchema(val mod: String, val name: String, val fields: List<SchemaField>)

sealed class ResponseBody {
    data class LaunchR(val v: Launched) : ResponseBody()
    data class StatusR(val v: Status) : ResponseBody()
    data class ConfigR(val mods: List<ModConfig>) : ResponseBody()
    data class ConfigSetR(val v: ConfigSet) : ResponseBody()
    data class FileR(val v: FileData) : ResponseBody()
    data class WrittenR(val size: Long) : ResponseBody()
    data class DiskUsageR(val df: String) : ResponseBody()
    data class SchemaR(val v: ModSchema) : ResponseBody()
}

data class Response(val id: Int, val code: Int, val message: String, val body: ResponseBody?)

sealed class LinkEvent {
    data object StatusChanged : LinkEvent()
    data class ConfigChanged(val mod: String) : LinkEvent()
    data class Closing(val reason: String) : LinkEvent()
}

sealed class ServerMessage {
    data class W(val v: Welcome) : ServerMessage()
    data class R(val v: Response) : ServerMessage()
    data class E(val v: LinkEvent) : ServerMessage()
    data object Unknown : ServerMessage()
}

object ServerMessages {
    private fun settings(fs: List<ProtoFields>) = fs.map { Setting(it.string(1), it.string(2)) }

    fun decode(b: ByteArray): ServerMessage {
        val m = ProtoFields.parse(b)
        m.message(1)?.let { w ->
            return ServerMessage.W(Welcome(w.int(1), w.string(2), w.int(3), w.varints(4).map { it.toInt() }))
        }
        m.message(2)?.let { r -> return ServerMessage.R(response(r)) }
        m.message(3)?.let { e ->
            val ev = when {
                e.has(1) -> LinkEvent.StatusChanged
                e.has(2) -> LinkEvent.ConfigChanged(e.message(2)!!.string(1))
                e.has(3) -> LinkEvent.Closing(e.message(3)!!.string(1))
                else -> return ServerMessage.Unknown
            }
            return ServerMessage.E(ev)
        }
        return ServerMessage.Unknown
    }

    private fun response(r: ProtoFields): Response {
        val body: ResponseBody? = when {
            r.has(4) -> r.message(4)!!.let { ResponseBody.LaunchR(Launched(it.int(1), it.bool(2))) }
            r.has(5) -> r.message(5)!!.let { s ->
                ResponseBody.StatusR(Status(s.string(1), s.string(2), s.bool(3),
                    s.messages(4).map { a -> AppEntry(a.string(1), a.string(2), a.int(3), a.bool(4)) }, s.string(5)))
            }
            r.has(6) -> ResponseBody.ConfigR(r.message(6)!!.messages(1).map { ModConfig(it.string(1), settings(it.messages(2))) })
            r.has(7) -> r.message(7)!!.let { ResponseBody.ConfigSetR(ConfigSet(settings(it.messages(1)), it.bool(2), it.bool(3))) }
            r.has(8) -> r.message(8)!!.let { ResponseBody.FileR(FileData(it.bool(1), it.long(2), it.long(3), it.bytes(4))) }
            r.has(9) -> ResponseBody.WrittenR(r.message(9)!!.long(1))
            r.has(10) -> ResponseBody.DiskUsageR(r.message(10)!!.string(1))
            r.has(11) -> r.message(11)!!.let { s ->
                ResponseBody.SchemaR(ModSchema(s.string(1), s.string(2), s.messages(3).map { f ->
                    SchemaField(f.string(1), f.string(2), f.string(3), f.string(4), f.strings(5),
                        f.int(6), f.int(7), f.int(8), f.string(9), f.bool(10))
                }))
            }
            else -> null
        }
        return Response(r.int(1), r.int(2), r.string(3), body)
    }
}
