// SPDX-License-Identifier: AGPL-3.0-or-later
package org.tgcast.android.ui

import org.tgcast.android.Lang
import org.tgcast.android.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.tgcast.android.Conn
import org.tgcast.android.Goggles
import org.tgcast.android.bridge.Ep
import org.tgcast.android.cast.Cast
import org.tgcast.android.cast.CastPhase
import org.tgcast.android.cast.CastSettings
import org.tgcast.android.cast.ScreenEncoder

/** One line: session, health, apps, battery. */
fun statusLine(s: org.tgcast.android.link.Status): String {
    val t = s.tgd
    val session = when {
        !t.sessionRunning -> tr("세션 없음", "no session")
        t.sessionMode == org.tgcast.android.link.SessionMode.BOOT -> tr("부팅 시 시작", "started at boot")
        else -> tr("수동 시작", "started by hand")
    }
    val health = if (t.healthy) tr("정상", "healthy") else tr("상태 점검 실패", "health check failed")
    val battery = t.batterySoc?.let { " · " + tr("배터리", "battery") + " $it%" + (if (t.charging) "⚡" else "") } ?: ""
    return "$session · $health · " + tr("앱 ${s.apps.size}개", "${s.apps.size} apps") + battery
}

@Composable
fun Dot(color: Color) = Box(Modifier.size(12.dp).clip(CircleShape).background(color))

@Composable
fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

/** Connection state with what to do about it. */
@Composable
fun ConnectionCard() {
    val conn by Goggles.conn.collectAsState()
    val (color, title, hint) = when (val c = conn) {
        Conn.NoDevice -> Triple(Color.Gray, tr("고글이 연결되지 않음", "Goggles not connected"),
            tr("USB-C 케이블(OTG)로 DJI Goggles 3를 이 기기에 연결하세요. 고글은 tinkerglass가 설치되어 있고 모드가 실행 중이어야 합니다.", "Connect DJI Goggles 3 to this device with a USB-C (OTG) cable. The goggles need tinkerglass installed and its mods running."))
        Conn.NeedsPermission -> Triple(Color(0xFFE0A100), tr("USB 권한 필요", "USB permission needed"), tr("화면에 뜬 USB 권한 요청에서 '허용'을 누르세요.", "Tap 'Allow' in the USB permission request on screen."))
        Conn.PermissionDenied -> Triple(Color(0xFFD93025), tr("USB 권한이 거부됨", "USB permission denied"), tr("아래 '다시 연결'을 누르고 권한을 허용하세요.", "Tap 'Reconnect' below and allow access."))
        Conn.Connecting -> Triple(Color(0xFFE0A100), tr("연결 중…", "Connecting…"), tr("고글의 tinkerglass 제어 링크에 연결하고 있습니다.", "Connecting to the goggles' tinkerglass control link."))
        Conn.NotTinkerglass -> Triple(Color(0xFFD93025), tr("tinkerglass USB 모드가 아님", "Not in the tinkerglass USB mode"),
            tr("고글이 기본(DJI) USB 모드입니다. tinkerglass가 설치되어 있는지, 전원을 켠 뒤 모드가 시작되었는지 확인하세요. 설치는 tinkerglass 웹앱(PC의 Chrome/Edge)으로 합니다.", "The goggles are in the stock (DJI) USB mode. Check that tinkerglass is installed and that its mods started after power-on. Install it with the tinkerglass web app (Chrome/Edge on a PC)."))
        is Conn.Connected -> Triple(Color(0xFF1E8E3E), tr("연결됨 · tinkerglass ${c.welcome.version}", "Connected · tinkerglass ${c.welcome.version}"),
            c.status?.let { s -> statusLine(s) } ?: "")
        is Conn.Failed -> Triple(Color(0xFFD93025), tr("연결 실패", "Connection failed"), c.message)
    }
    SectionCard(tr("고글 연결", "Goggles connection")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(color); Spacer(Modifier.width(8.dp)); Text(title, fontWeight = FontWeight.Medium)
        }
        if (hint.isNotEmpty()) Text(hint, style = MaterialTheme.typography.bodyMedium)
        if (conn !is Conn.Connected && conn !is Conn.Connecting)
            OutlinedButton(onClick = { Goggles.disconnect(Conn.NoDevice); Goggles.connect() }) { Text(tr("다시 연결", "Reconnect")) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CastScreen(wide: Boolean, onStartCast: () -> Unit) {
    val ctx = LocalContext.current
    val conn by Goggles.conn.collectAsState()
    val cast by Cast.state.collectAsState()
    var settings by remember { mutableStateOf(CastSettings.load(ctx)) }
    val codecs = remember { runCatching { ScreenEncoder.available() }.getOrDefault(emptyList()) }
    fun change(s: CastSettings) { settings = s; s.save(ctx) }
    val active = cast.phase == CastPhase.STARTING || cast.phase == CastPhase.STREAMING || cast.phase == CastPhase.RECONNECTING

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(tr("고글로 화면 전송 (USB)", "Cast to the goggles (USB)"), style = MaterialTheme.typography.headlineSmall)
        ConnectionCard()

        SectionCard(tr("화면 전송", "Cast")) {
            val (color, label) = when (cast.phase) {
                CastPhase.IDLE -> Color.Gray to tr("대기", "Idle")
                CastPhase.STARTING -> Color(0xFFE0A100) to tr("시작 중", "Starting")
                CastPhase.STREAMING -> Color(0xFF1E8E3E) to tr("전송 중", "Casting")
                CastPhase.RECONNECTING -> Color(0xFFE0A100) to tr("재연결 대기", "Reconnecting")
                CastPhase.ERROR -> Color(0xFFD93025) to tr("오류", "Error")
            }
            Row(verticalAlignment = Alignment.CenterVertically) { Dot(color); Spacer(Modifier.width(8.dp)); Text(label, fontWeight = FontWeight.Medium) }
            if (cast.message.isNotEmpty()) Text(cast.message)
            if (cast.encoder.isNotEmpty()) Text(cast.encoder, style = MaterialTheme.typography.bodySmall)
            if (!active) {
                Button(onClick = onStartCast, enabled = conn is Conn.Connected) { Text(tr("전송 시작", "Start cast")) }
                if (conn !is Conn.Connected) Text(tr("고글이 연결되면 시작할 수 있습니다.", "You can start once the goggles are connected."), style = MaterialTheme.typography.bodySmall)
            } else {
                Button(onClick = { Cast.stop(ctx) }) { Text(tr("전송 중지", "Stop cast")) }
            }
            // some makers stop or slow background apps even with a foreground service
            val pm = ctx.getSystemService(android.os.PowerManager::class.java)
            if (pm != null && !pm.isIgnoringBatteryOptimizations(ctx.packageName)) {
                Text(tr("다른 앱으로 넘어가도 전송이 이어지게 하려면 이 앱의 배터리 최적화를 해제하세요(삼성·샤오미 등).", "To keep casting while another app is in front, turn off battery optimization for this app (Samsung, Xiaomi and others)."),
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = {
                    runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                }) { Text(tr("배터리 최적화 설정 열기", "Open battery optimization settings")) }
            }
            Text(tr("전송 시작 후 화면 공유 창에서 '전체 화면'을 선택하세요. 그러면 다른 앱으로 넘어가도 그 화면이 고글에 계속 보입니다.", "After starting, choose 'Entire screen' in the sharing dialog. Then other apps keep showing on the goggles when you switch to them."),
                style = MaterialTheme.typography.bodySmall)
            Text(tr("기기 화면 전체가 1920×1080으로 고글에 표시됩니다(비율이 다르면 검은 여백). 세로 화면보다 가로 화면이 크게 보입니다. 비행 중에는 사용하지 마세요.", "The whole screen appears on the goggles at 1920×1080 (black bars if the shape differs). Landscape looks larger than portrait. Do not use while flying."),
                style = MaterialTheme.typography.bodySmall)
        }

        cast.stats?.let { s ->
            SectionCard(tr("전송 상태", "Stream status")) {
                Text(buildString {
                    append(tr("프레임 %.0f fps · %.1f Mbps\n", "Frames %.0f fps · %.1f Mbps\n").format(s.fps, s.mbps))
                    append(if (Lang.korean) "지연(전송→표시) ${s.sendToShownP50Ms?.let { "%.0f ms".format(it) } ?: "측정 중"}" else "Latency (send→shown) ${s.sendToShownP50Ms?.let { "%.0f ms".format(it) } ?: "measuring"}")
                    append(if (Lang.korean) " · 고글 디코딩 ${s.decodeP50Ms?.let { "%.1f ms".format(it) } ?: "-"}\n" else " · goggles decode ${s.decodeP50Ms?.let { "%.1f ms".format(it) } ?: "-"}\n")
                    append(tr("버린 프레임: 고글 ${s.droppedOnGoggles} · 이 기기 ${s.droppedHere}", "Dropped frames: goggles ${s.droppedOnGoggles} · this device ${s.droppedHere}"))
                }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        }

        SectionCard(tr("헤드 트래킹", "Head tracking")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("고글 머리 방향 받기", "Receive head orientation"), Modifier.weight(1f))
                Switch(checked = settings.headTracking, onCheckedChange = {
                    change(settings.copy(headTracking = it)); Cast.setHeadTracking(it)
                })
            }
            cast.pose?.let { p ->
                Text("yaw %.1f° · pitch %.1f° · roll %.1f°".format(p.yaw, p.pitch, p.roll), fontFamily = FontFamily.Monospace)
            }
            TextButton(onClick = { Cast.recenter() }, enabled = cast.phase == CastPhase.STREAMING && settings.headTracking) { Text(tr("정면 재설정", "Recenter")) }
            Text(tr("머리 방향은 이 앱에 표시만 됩니다. PC 게임용 헤드 트래킹(opentrack)은 Windows 프로그램에서 지원합니다.", "Head orientation is only shown in this app. Head tracking for PC games (opentrack) is in the Windows program."), style = MaterialTheme.typography.bodySmall)
        }

        SectionCard(tr("전송 품질", "Stream quality")) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CastSettings.PRESETS.forEach { (name, mbps, fps) ->
                    FilterChip(selected = settings.bitrateMbps == mbps && settings.fps == fps, enabled = !active,
                        onClick = { change(settings.copy(bitrateMbps = mbps, fps = fps)) }, label = { Text("$name ($mbps Mbps, $fps fps)") })
                }
            }
            Text(tr("비트레이트: ${settings.bitrateMbps} Mbps", "Bit rate: ${settings.bitrateMbps} Mbps"))
            Slider(value = settings.bitrateMbps.toFloat(), valueRange = CastSettings.BITRATES.first.toFloat()..CastSettings.BITRATES.last.toFloat(),
                onValueChange = { change(settings.copy(bitrateMbps = it.toInt())) },
                onValueChangeFinished = { Cast.setBitrate(settings.bitrateMbps) })
            Text(tr("프레임 레이트", "Frame rate"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CastSettings.FPS.forEach { f -> FilterChip(selected = settings.fps == f, enabled = !active, onClick = { change(settings.copy(fps = f)) }, label = { Text("$f fps") }) }
            }
            Text(tr("코덱", "Codec"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(Ep.CODEC_H264 to "H.264", Ep.CODEC_HEVC to "H.265").forEach { (c, n) ->
                    val ok = codecs.any { it.codec == c }
                    FilterChip(selected = settings.codec == c, enabled = !active && ok, onClick = { change(settings.copy(codec = c)) },
                        label = { Text(if (ok) n else tr("$n (이 기기 미지원)", "$n (not supported here)")) })
                }
            }
            Text(tr("키프레임 간격", "Key frame interval"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CastSettings.GOPS.forEach { g -> FilterChip(selected = settings.gopSeconds == g, enabled = !active, onClick = { change(settings.copy(gopSeconds = g)) }, label = { Text(tr("${g.toInt()}초", "${g.toInt()} s")) }) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("자동 재연결", "Auto reconnect"))
                    Text(tr("케이블이 빠졌다가 2분 안에 다시 연결되면 이어서 전송", "Continue casting if the cable is reconnected within 2 minutes"), style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = settings.autoReconnect, enabled = !active, onCheckedChange = { change(settings.copy(autoReconnect = it)) })
            }
            Text(tr("해상도는 고글 패널에 맞춰 1920×1080 고정입니다(고글 쪽에 크기 조절 기능이 없음). 프레임·코덱·간격은 전송 중지 후 바꿀 수 있고, 비트레이트는 전송 중에도 바뀝니다.", "The resolution is fixed at 1920×1080 to match the goggles' panel (the goggles cannot scale). Frame rate, codec and interval change after stopping the cast; the bit rate changes while casting."),
                style = MaterialTheme.typography.bodySmall)
        }

        if (cast.log.isNotEmpty()) SectionCard(tr("연결·전송 기록", "Connection & cast record")) {
            Text(cast.log.takeLast(15).joinToString("\n"), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = {
                ctx.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND)
                    .setType("text/plain").putExtra(android.content.Intent.EXTRA_SUBJECT, tr("TG Cast 연결 기록", "TG Cast connection record"))
                    .putExtra(android.content.Intent.EXTRA_TEXT, cast.log.joinToString("\n")), tr("기록 공유", "Share record")))
            }) { Text(tr("기록 공유", "Share record")) }
        }
    }
}
