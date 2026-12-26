// SPDX-License-Identifier: AGPL-3.0-or-later
package org.tgcast.android.ui

import org.tgcast.android.Lang
import org.tgcast.android.tr
import android.content.Intent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.tgcast.android.Conn
import org.tgcast.android.Goggles
import org.tgcast.android.link.PowerAction

/** Logs the goggles keep (tinkerglass contract/device.json paths). */
private val LOGS get() = listOf(
    "tinkerglass" to "/data/tinkerglass/log/tinkerglass.log",
    tr("PC Display 브리지", "PC Display bridge") to "/data/tinkerglass/run/pcdisplay/bridge.log",
    tr("Screen Cast 브리지", "Screen Cast bridge") to "/data/tinkerglass/run/screencast/bridge.log",
    "Network" to "/data/tinkerglass/run/network/network.log",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LogsScreen() {
    val conn by Goggles.conn.collectAsState()
    if (conn !is Conn.Connected) return NeedsConnection()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var which by remember { mutableStateOf(0) }
    var text by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    fun load() {
        loading = true
        scope.launch {
            Goggles.call { it.readTail(LOGS[which].second, 48 * 1024) }
                .onSuccess { b -> text = b?.let { String(it, Charsets.UTF_8).lines().takeLast(600).joinToString("\n") } ?: tr("(파일 없음: 아직 실행된 적이 없을 수 있습니다)", "(no such file: it may never have run)") }
                .onFailure { text = tr("읽지 못했습니다: ${it.message}\n(고글의 제어 링크가 이 파일을 읽을 권한이 없을 수 있습니다)", "Could not read: ${it.message}\n(the goggles' control link may not be allowed to read this file)") }
            loading = false
        }
    }
    LaunchedEffect(which) { load() }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(tr("로그", "Logs"), style = MaterialTheme.typography.headlineSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LOGS.forEachIndexed { i, (n, _) -> FilterChip(selected = which == i, onClick = { which = i }, label = { Text(n) }) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { load() }, enabled = !loading) { Text(if (loading) tr("읽는 중…", "Reading…") else tr("새로고침", "Refresh")) }
            OutlinedButton(onClick = {
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "tinkerglass ${LOGS[which].first} log").putExtra(Intent.EXTRA_TEXT, text), tr("로그 공유", "Share log")))
            }, enabled = text.isNotEmpty()) { Text(tr("공유", "Share")) }
        }
        SelectionContainer {
            Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp,
                modifier = Modifier.verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SystemScreen() {
    val conn by Goggles.conn.collectAsState()
    val c = conn as? Conn.Connected ?: return NeedsConnection()
    val scope = rememberCoroutineScope()
    var df by remember { mutableStateOf("") }   // the mounts as text, or the error
    var msg by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<Int?>(null) }
    var showTgd by remember { mutableStateOf(false) }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(tr("시스템", "System"), style = MaterialTheme.typography.headlineSmall)
        SectionCard(tr("상태", "Status")) {
            val s = c.status
            Text(buildString {
                append(tr("tinkerglass ${c.welcome.version} (제어 프로토콜 v${c.welcome.protocol})\n", "tinkerglass ${c.welcome.version} (control protocol v${c.welcome.protocol})\n"))
                if (s != null) append(statusLine(s))
            })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { Goggles.refreshStatus() }) { Text(tr("새로고침", "Refresh")) }
                OutlinedButton(onClick = { showTgd = !showTgd }) { Text(if (showTgd) tr("상세 숨기기", "Hide details") else tr("상세(tgd) 보기", "Show details (tgd)")) }
            }
            if (showTgd) SelectionContainer {
                Text(s?.let { tgdDetails(it) }.orEmpty(), fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                    modifier = Modifier.horizontalScroll(rememberScrollState()))
            }
        }
        SectionCard(tr("저장 공간", "Storage")) {
            OutlinedButton(onClick = { scope.launch { Goggles.call { it.diskUsage() }.onSuccess { df = mountsText(it) }.onFailure { df = tr("실패: ${it.message}", "Failed: ${it.message}") } } }) { Text(tr("확인", "Confirm")) }
            if (df.isNotEmpty()) Text(df, fontFamily = FontFamily.Monospace, fontSize = 11.sp, modifier = Modifier.horizontalScroll(rememberScrollState()))
        }
        SectionCard(tr("고글 제어", "Goggles control")) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { confirm = 0 }) { Text(tr("UI 재시작", "Restart UI")) }
                OutlinedButton(onClick = { confirm = PowerAction.REBOOT }) { Text(tr("재부팅", "Reboot")) }
                OutlinedButton(onClick = { confirm = PowerAction.OFF }) { Text(tr("전원 끄기", "Power off")) }
            }
            if (msg.isNotEmpty()) Text(msg)
        }
    }
    confirm?.let { action ->
        val what = when (action) { 0 -> tr("고글 UI를 모드와 함께 다시 시작", "Restart the goggles' UI with its mods"); PowerAction.REBOOT -> tr("고글 재부팅", "Reboot the goggles"); else -> tr("고글 전원 끄기(전원 버튼으로만 켜짐)", "Power off the goggles (only the power button turns them on)") }
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text(tr("확인", "Confirm")) }, text = { Text(tr("$what 할까요? 진행 중인 화면 전송은 끊깁니다.", "$what? A running cast will stop.")) },
            confirmButton = { Button(onClick = {
                confirm = null
                scope.launch {
                    Goggles.call { if (action == 0) it.reload() else it.power(action) }
                        .onSuccess { msg = tr("$what 요청을 보냈습니다.", "Sent: $what.") }.onFailure { msg = tr("실패: ${it.message}", "Failed: ${it.message}") }
                }
            }) { Text(tr("실행", "Run")) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(tr("취소", "Cancel")) } })
    }
}

/** `tgd status` as the goggles report it, one fact per line. */
fun tgdDetails(s: org.tgcast.android.link.Status): String {
    val t = s.tgd
    fun yn(b: Boolean) = if (b) tr("예", "yes") else tr("아니요", "no")
    return buildString {
        appendLine(tr("설치된 버전", "installed version") + ": " + t.version.ifEmpty { "-" } + if (t.installed) "" else tr(" (설치 안 됨)", " (not installed)"))
        appendLine(tr("부팅 시 자동 시작", "start at boot") + ": " + yn(t.bootStart) + if (t.disabled) tr(" (비상 정지 켜짐)", " (kill switch on)") else "")
        appendLine(tr("tinkerglass USB 모드", "tinkerglass USB mode") + ": " + yn(t.usbActive))
        t.batterySoc?.let { appendLine(tr("배터리", "battery") + ": $it%" + (if (t.charging) tr(", 충전 중", ", charging") else "") +
            (t.batteryTempC?.let { c -> ", %.1f°C".format(c) } ?: "")) }
        if (t.lastCrash.isNotEmpty()) appendLine(tr("마지막 오류", "last crash") + ": " + t.lastCrash)
        appendLine(tr("모드", "mods") + ":")
        t.mods.forEach { m -> appendLine("  ${m.id} ${m.version}" + if (m.core) " (core)" else "") }
    }.trimEnd()
}

/** The mounts as a small table. */
fun mountsText(ms: List<org.tgcast.android.link.Mount>): String = buildString {
    appendLine(tr("위치            전체      사용      남음", "path            total     used      free"))
    fun mb(kb: Long) = if (kb >= 1024 * 1024) "%.1fG".format(kb / 1048576.0) else "${kb / 1024}M"
    ms.forEach { m -> appendLine("%-14s %8s %8s %8s".format(m.path.take(14), mb(m.totalKb), mb(m.usedKb), mb(m.availKb))) }
}.trimEnd()

/** Indent one-line JSON for reading. */
fun prettyJson(s: String): String {
    val out = StringBuilder(); var depth = 0; var inStr = false; var esc = false
    for (ch in s) {
        if (inStr) { out.append(ch); if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inStr = false; continue }
        when (ch) {
            '"' -> { inStr = true; out.append(ch) }
            '{', '[' -> { depth++; out.append(ch).append('\n').append("  ".repeat(depth)) }
            '}', ']' -> { depth = (depth - 1).coerceAtLeast(0); out.append('\n').append("  ".repeat(depth)).append(ch) }
            ',' -> out.append(ch).append('\n').append("  ".repeat(depth))
            ':' -> out.append(": ")
            ' ' -> {}
            else -> out.append(ch)
        }
    }
    return out.toString()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AboutScreen() {
    val ctx = LocalContext.current
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(tr("정보", "About"), style = MaterialTheme.typography.headlineSmall)
        // each language named in itself, so it can be found whatever the current language
        SectionCard("언어 / Language") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(Lang.Mode.SYSTEM to tr("시스템 기본", "System default"), Lang.Mode.KO to "한국어", Lang.Mode.EN to "English")
                    .forEach { (m, name) ->
                        FilterChip(selected = Lang.mode == m, onClick = { Lang.set(ctx, m) }, label = { Text(name) })
                    }
            }
            Text(tr("시스템 기본은 휴대폰 언어를 따릅니다(한국어가 아니면 영어).", "System default follows the phone's language (English unless the phone is set to Korean)."),
                style = MaterialTheme.typography.bodySmall)
        }
        SectionCard("TG Cast ${org.tgcast.android.BuildConfig_VERSION}") {
            Text(tr("Android 기기 화면을 USB로 DJI Goggles 3에 보내고, 고글의 tinkerglass 모드를 관리하는 비공식 앱입니다. tinkerglass의 PC Display 모드와 제어 프로토콜을 사용합니다.", "An unofficial app that sends this Android device's screen to DJI Goggles 3 over USB and manages the goggles' tinkerglass mods. It uses tinkerglass's PC Display mod and control protocol."))
            Text(tr("실험적 소프트웨어입니다. 비행 중에는 사용하지 마세요. DJI와 무관하며 DJI가 승인하지 않았습니다.", "Experimental software. Do not use while flying. Not affiliated with or endorsed by DJI."))
        }
        SectionCard(tr("라이선스와 출처", "License and credits")) {
            Text(tr("GNU Affero General Public License v3.0 이상(AGPL-3.0-or-later). 이 앱을 배포하거나 네트워크로 제공하면 전체 소스코드를 함께 제공해야 합니다.", "GNU Affero General Public License v3.0 or later (AGPL-3.0-or-later). If you distribute this app or offer it over a network, you must provide its complete source code."))
            Text("toolya — https://toolya.dev")
            Text(tr("tinkerglass — https://github.com/tinkerglass-org/tinkerglass (Copyright (c) 2026 Zuim; toolya와 natartos, Copyright (c) 2026 grom-labs 기반)", "tinkerglass — https://github.com/tinkerglass-org/tinkerglass (Copyright (c) 2026 Zuim; based on toolya and natartos, Copyright (c) 2026 grom-labs)"))
            Text(tr("eyepiece-pc 브리지 프로토콜 — https://github.com/tinkerglass-org/eyepiece-pc", "eyepiece-pc bridge protocol — https://github.com/tinkerglass-org/eyepiece-pc"))
            Text(tr("DJI, Goggles 3 및 관련 제품명은 SZ DJI Technology Co., Ltd.의 상표입니다.", "DJI, Goggles 3 and related product names are trademarks of SZ DJI Technology Co., Ltd."))
        }
        SectionCard(tr("이 앱에 없는 기능", "Not in this app")) {
            Text(tr("모드 설치·업데이트·제거·원상복구, 마켓플레이스, 서명 검증, 펌웨어 확인, 개발자 터미널, 원격 화면, Screen Cast 뷰어, 배경 이미지·OSD 폰트 업로드는 아직 이 앱에 없습니다. tinkerglass 웹앱(https://tinkerglass.org/app/, Chrome/Edge)을 사용하세요.", "Installing, updating, removing and restoring mods, the marketplace, signature checks, firmware checks, the developer terminal, the remote screen, the Screen Cast viewer and background image or OSD font uploads are not in this app yet. Use the tinkerglass web app (https://tinkerglass.org/app/, Chrome/Edge)."),
                style = MaterialTheme.typography.bodyMedium)
        }
    }
}
