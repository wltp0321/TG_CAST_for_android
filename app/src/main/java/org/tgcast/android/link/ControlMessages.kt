// SPDX-License-Identifier: AGPL-3.0-or-later
// tinkerglass control protocol V2 (tinkerglass: contract/tinkerglass-control.proto, PROTOCOL_V2,
// tinkerglass after 0.5.0). Field numbers are those of that file; only what this app uses is coded.
// V1 (tinkerglass 0.1.1 to 0.5.0) is not spoken: such goggles answer our Hello with their Welcome
// and the app asks for a tinkerglass update.
package org.tgcast.android.link

import org.tgcast.android.proto.ProtoFields
import org.tgcast.android.proto.ProtoWriter
import org.tgcast.android.tr

object Role { const val WEB_APP = 1; const val PC_APP = 2; const val CLI = 3 }
object Topic { const val STATUS = 1; const val CONFIG = 2; const val LOG = 3 }
object PowerAction { const val REBOOT = 1; const val OFF = 2 }
object SessionMode { const val BOOT = 1; const val START = 2 }

/** Response codes (enum Code). */
object Code {
    const val OK = 0; const val UNKNOWN_REQUEST = 1; const val INVALID = 2; const val NOT_INSTALLED = 3
    const val NO_UI = 4; const val ALREADY_RUNNING = 5; const val FAILED = 6; const val TIMEOUT = 7
    const val DENIED = 8; const val NOT_FOUND = 9; const val IO = 10; const val ENDING = 11; const val BUSY = 12

    fun describe(code: Int): String = when (code) {
        OK -> tr("성공", "OK")
        UNKNOWN_REQUEST -> tr("고글의 tinkerglass가 이 요청을 모릅니다", "the goggles' tinkerglass does not know this request")
        INVALID -> tr("잘못된 요청", "invalid request")
        NOT_INSTALLED -> tr("해당 모드가 설치되어 있지 않습니다", "that mod is not installed")
        NO_UI -> tr("고글 메뉴가 요청을 받지 않았습니다 (세션이 실행 중이 아님)", "the goggles' menu did not take the request (no session runs)")
        ALREADY_RUNNING -> tr("이미 실행 중", "already running")
        FAILED -> tr("앱이 시작되지 않았거나 시작 중 종료되었습니다", "the app did not start or exited while starting")
        TIMEOUT -> tr("앱이 제한 시간 안에 준비되지 않았습니다", "the app was not ready in time")
        DENIED -> tr("허용되지 않는 위치입니다", "location not allowed")
        NOT_FOUND -> tr("파일·모드·설정을 찾을 수 없습니다", "file, mod or setting not found")
        IO -> tr("고글이 읽기/쓰기를 하지 못했습니다", "the goggles could not read or write")
        ENDING -> tr("요청으로 세션이 끝납니다", "the request ends the session")
        BUSY -> tr("고글이 바쁩니다 (동시 연결·스트림 한도)", "the goggles are busy (stream or request limit)")
        else -> tr("알 수 없는 코드 $code", "unknown code $code")
    }
}

const val PROTOCOL = 2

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
    data class GetManifest(val mod: String) : RequestBody()
    data class Power(val action: Int) : RequestBody()
    data class StreamOpen(val service: String, val pid: Int = 0) : RequestBody()
    data class StreamClose(val channel: Int) : RequestBody()
}

object ClientMessages {
    fun hello(role: Int, client: String, protocol: Int = PROTOCOL): ByteArray =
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
            is RequestBody.GetManifest -> r.message(10, ProtoWriter().string(1, body.mod))
            is RequestBody.Power -> r.message(11, ProtoWriter().int(1, body.action))
            is RequestBody.StreamOpen -> r.message(37, ProtoWriter().string(1, body.service).uint(2, body.pid))
            is RequestBody.StreamClose -> r.message(38, ProtoWriter().uint(1, body.channel))
        }
        return ProtoWriter().message(2, r).finish()
    }
}

// ---- goggles → client ----------------------------------------------------------------------

data class Welcome(val protocol: Int, val version: String)
data class Launched(val pid: Int, val ready: Boolean)
data class AppEntry(val entry: String, val label: String, val pid: Int, val ready: Boolean)
data class InstalledMod(val id: String, val version: String, val core: Boolean)

/** What the app shows of `tgd status` (TgdStatus); everything else is left out. */
data class TgdInfo(
    val installed: Boolean = false,
    val version: String = "",
    val mods: List<InstalledMod> = emptyList(),
    val bootStart: Boolean = false,
    val disabled: Boolean = false,
    val usbActive: Boolean = false,
    val lastCrash: String = "",
    val batterySoc: Int? = null,
    val charging: Boolean = false,
    val batteryTempC: Double? = null,
    val sessionRunning: Boolean = false,
    val sessionMode: Int = 0,
    val healthy: Boolean = false,
    val sessionStartedMs: Long = 0,
)

data class Status(val version: String, val apps: List<AppEntry>, val tgd: TgdInfo, val nowMs: Long) {
    val healthy get() = tgd.healthy
}
data class ModConfig(val mod: String, val values: List<Setting>)
data class ConfigSet(val values: List<Setting>, val reloadNeeded: Boolean, val reloading: Boolean)
data class FileData(val exists: Boolean, val size: Long, val offset: Long, val data: ByteArray)
data class Mount(val device: String, val path: String, val totalKb: Long, val usedKb: Long, val availKb: Long)

sealed class ResponseBody {
    data class LaunchR(val v: Launched) : ResponseBody()
    data class StatusR(val v: Status) : ResponseBody()
    data class ConfigR(val mods: List<ModConfig>) : ResponseBody()
    data class ConfigSetR(val v: ConfigSet) : ResponseBody()
    data class FileR(val v: FileData) : ResponseBody()
    data class WrittenR(val size: Long) : ResponseBody()
    data class DiskUsageR(val mounts: List<Mount>) : ResponseBody()
    data class ManifestR(val mod: String, val json: String) : ResponseBody()
    data class StreamOpenedR(val channel: Int) : ResponseBody()
}

data class Response(val id: Int, val code: Int, val message: String, val body: ResponseBody?)

sealed class LinkEvent {
    data object StatusChanged : LinkEvent()
    data class ConfigChanged(val mod: String) : LinkEvent()
    data class Closing(val reason: String) : LinkEvent()
    data class Log(val text: String) : LinkEvent()
    data class StreamClosed(val channel: Int, val reason: String) : LinkEvent()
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
        m.message(1)?.let { w -> return ServerMessage.W(Welcome(w.int(1), w.string(2))) }
        m.message(2)?.let { r -> return ServerMessage.R(response(r)) }
        m.message(3)?.let { e ->
            val ev = when {
                e.has(1) -> LinkEvent.StatusChanged
                e.has(2) -> LinkEvent.ConfigChanged(e.message(2)!!.string(1))
                e.has(3) -> LinkEvent.Closing(e.message(3)!!.string(1))
                e.has(4) -> LinkEvent.Log(e.message(4)!!.string(1))
                e.has(7) -> e.message(7)!!.let { LinkEvent.StreamClosed(it.int(1), it.string(2)) }
                else -> return ServerMessage.Unknown     // progress, shell output: not used here
            }
            return ServerMessage.E(ev)
        }
        return ServerMessage.Unknown
    }

    fun tgd(t: ProtoFields?): TgdInfo {
        if (t == null) return TgdInfo()
        val battery = t.message(21)
        val session = t.message(22)
        val info = session?.message(2)
        return TgdInfo(
            installed = t.bool(3),
            version = t.string(4),
            mods = t.messages(7).map { InstalledMod(it.string(1), it.string(2), it.int(3) == 1) },
            bootStart = t.bool(11),
            disabled = t.bool(14),
            usbActive = t.message(17)?.bool(2) ?: false,
            lastCrash = t.string(20),
            batterySoc = battery?.int(1),
            charging = battery?.bool(2) ?: false,
            batteryTempC = battery?.let { it.int(3) / 10.0 },
            sessionRunning = session?.bool(1) ?: false,
            sessionMode = info?.int(1) ?: 0,
            healthy = info?.bool(5) ?: false,
            sessionStartedMs = info?.long(4) ?: 0,
        )
    }

    private fun response(r: ProtoFields): Response {
        val body: ResponseBody? = when {
            r.has(4) -> r.message(4)!!.let { ResponseBody.LaunchR(Launched(it.int(1), it.bool(2))) }
            r.has(5) -> r.message(5)!!.let { s ->
                ResponseBody.StatusR(Status(s.string(1),
                    s.messages(4).map { a -> AppEntry(a.string(1), a.string(2), a.int(3), a.bool(4)) },
                    tgd(s.message(6)), s.long(7)))
            }
            r.has(6) -> ResponseBody.ConfigR(r.message(6)!!.messages(1).map { ModConfig(it.string(1), settings(it.messages(2))) })
            r.has(7) -> r.message(7)!!.let { ResponseBody.ConfigSetR(ConfigSet(settings(it.messages(1)), it.bool(2), it.bool(3))) }
            r.has(8) -> r.message(8)!!.let { ResponseBody.FileR(FileData(it.bool(1), it.long(2), it.long(3), it.bytes(4))) }
            r.has(9) -> ResponseBody.WrittenR(r.message(9)!!.long(1))
            r.has(10) -> ResponseBody.DiskUsageR(r.message(10)!!.messages(2).map {
                Mount(it.string(1), it.string(2), it.long(3), it.long(4), it.long(5))
            })
            r.has(11) -> r.message(11)!!.let { ResponseBody.ManifestR(it.string(1), it.string(2)) }
            r.has(20) -> ResponseBody.StreamOpenedR(r.message(20)!!.int(1))
            else -> null
        }
        return Response(r.int(1), r.int(2), r.string(3), body)
    }
}
