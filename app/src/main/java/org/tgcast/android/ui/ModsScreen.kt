// SPDX-License-Identifier: AGPL-3.0-or-later
// Installed apps (start them as a tap in the goggles' menu does) and every mod's settings, drawn
// from the mod's mod.json as installed (GetManifest: labels, ranges, help, secret, when), so each
// mod's settings are editable without its web panel. The goggles check the values again.
package org.tgcast.android.ui

import org.tgcast.android.Lang
import org.tgcast.android.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.tgcast.android.Conn
import org.tgcast.android.Goggles
import org.tgcast.android.link.ModConfig
import org.tgcast.android.link.ManifestSettings
import org.tgcast.android.link.ModSchema
import org.tgcast.android.link.RequestBody
import org.tgcast.android.link.SchemaField
import org.tgcast.android.link.Setting

@Composable
fun NeedsConnection() {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { ConnectionCard() }
}

@Composable
fun ModsScreen() {
    val conn by Goggles.conn.collectAsState()
    val c = conn as? Conn.Connected ?: return NeedsConnection()
    val epoch by Goggles.configEpoch.collectAsState()
    val scope = rememberCoroutineScope()
    var mods by remember { mutableStateOf<List<ModConfig>?>(null) }
    var error by remember { mutableStateOf("") }
    var open by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf("") }

    LaunchedEffect(epoch, c.welcome.version) {
        Goggles.call { it.getConfig("") }.onSuccess { mods = it; error = "" }.onFailure { error = it.message ?: "" }
    }

    open?.let { id -> return ModSettings(id, onBack = { open = null }) }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(tr("모드", "Mods"), style = MaterialTheme.typography.headlineSmall)
        SectionCard(tr("설치된 앱 (고글 메뉴 항목)", "Installed apps (goggles menu entries)")) {
            val apps = c.status?.apps.orEmpty()
            if (apps.isEmpty()) Text(tr("앱이 없거나 상태를 아직 받지 못했습니다.", "No apps, or the status has not arrived yet."))
            apps.forEach { a ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(a.label.ifEmpty { a.entry })
                        Text(if (a.pid != 0) (if (Lang.korean) "실행 중 (pid ${a.pid}${if (a.ready) ", 준비됨" else ""})" else "Running (pid ${a.pid}${if (a.ready) ", ready" else ""})") else tr("중지됨", "Stopped"),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = {
                        scope.launch {
                            note = tr("${a.label} 시작 중…", "Starting ${a.label}…")
                            Goggles.call { it.launch(RequestBody.Launch(a.entry, replace = false, readyTimeoutMs = 15000)) }
                                .onSuccess { note = "${a.label}: pid ${it.pid}${if (it.ready) tr(", 준비됨", ", ready") else ""}"; Goggles.refreshStatus() }
                                .onFailure { note = "${a.label}: ${it.message}" }
                        }
                    }) { Text(tr("고글에서 실행", "Run on goggles")) }
                }
            }
            if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall)
            Text(tr("PC Display는 '화면 전송' 탭에서 시작하세요. 실행한 앱은 고글의 Back 버튼으로 닫습니다.", "Start PC Display from the Cast tab. Close a started app with the goggles' Back button."), style = MaterialTheme.typography.bodySmall)
        }
        SectionCard(tr("모드 설정", "Mod settings")) {
            if (error.isNotEmpty()) Text(tr("설정을 읽지 못했습니다: $error", "Could not read the settings: $error"))
            val list = mods
            if (list == null && error.isEmpty()) Text(tr("불러오는 중…", "Loading…"))
            list?.forEach { m ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(m.mod)
                        Text(tr("설정 ${m.values.size}개", "${m.values.size} settings"), style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedButton(onClick = { open = m.mod }) { Text(tr("설정", "Settings")) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModSettings(mod: String, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val epoch by Goggles.configEpoch.collectAsState()
    var schema by remember { mutableStateOf<ModSchema?>(null) }
    val stored = remember { mutableStateMapOf<String, String>() }
    val edits = remember { mutableStateMapOf<String, String>() }
    var msg by remember { mutableStateOf("") }
    var reloadNeeded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(mod, epoch) {
        Goggles.call { l -> ManifestSettings.parse(mod, l.manifest(mod)) to l.getConfig(mod) }.onSuccess { (s, cfg) ->
            schema = s
            stored.clear(); cfg.firstOrNull()?.values?.forEach { stored[it.key] = it.value }
        }.onFailure { msg = tr("불러오기 실패: ${it.message}", "Loading failed: ${it.message}") }
    }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onBack) { Text(tr("← 모드 목록", "← Mods")) }
        Text(schema?.name?.ifEmpty { mod } ?: mod, style = MaterialTheme.typography.headlineSmall)
        val s = schema
        if (s == null) Text(msg.ifEmpty { tr("불러오는 중…", "Loading…") })
        // a field with "when" shows only while the settings it names hold one of its values
        s?.visible { f -> edits[f.key] ?: stored[f.key] ?: f.defaultValue }?.forEach { f ->
            val value = edits[f.key] ?: stored[f.key] ?: f.defaultValue
            SectionCard(f.label.ifEmpty { f.key }) {
                FieldEditor(f, value) { edits[f.key] = it }
                if (f.help.isNotEmpty()) Text(f.help, style = MaterialTheme.typography.bodySmall)
                Text(buildString {
                    append(if (Lang.korean) "기본값 ${f.defaultValue.ifEmpty { "(없음)" }}" else "Default ${f.defaultValue.ifEmpty { "(none)" }}")
                    if (!f.live) append(tr(" · 바꾸면 고글 UI 재시작 필요", " · changing it restarts the goggles' UI"))
                }, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (s != null && s.fields.isEmpty()) Text(tr("이 모드에는 설정이 없습니다.", "This mod has no settings."))
        if (s != null && s.fields.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = edits.isNotEmpty() && !busy, onClick = {
                    busy = true
                    scope.launch {
                        val values = edits.map { (k, v) -> Setting(k, v) }
                        Goggles.call { it.setConfig(mod, values, apply = false) }.onSuccess { r ->
                            r.values.forEach { v -> stored[v.key] = v.value }
                            val changed = r.values.filter { v -> edits[v.key] != null && edits[v.key] != v.value }
                            edits.clear()
                            reloadNeeded = r.reloadNeeded
                            msg = "저장됨" + (if (changed.isNotEmpty()) (if (Lang.korean) " (고글이 값을 조정함: ${changed.joinToString { "${it.key}=${it.value}" }})" else " (the goggles adjusted: ${changed.joinToString { "${it.key}=${it.value}" }})") else "") +
                                (if (r.reloadNeeded) tr(". 적용하려면 고글 UI를 재시작하세요.", ". Restart the goggles' UI to apply.") else ".")
                        }.onFailure { msg = tr("저장 실패: ${it.message}", "Saving failed: ${it.message}") }
                        busy = false
                    }
                }) { Text(tr("저장", "Save")) }
                OutlinedButton(enabled = edits.isNotEmpty(), onClick = { edits.clear(); msg = "" }) { Text(tr("되돌리기", "Revert")) }
                if (reloadNeeded) OutlinedButton(onClick = {
                    scope.launch { Goggles.call { it.reload() }.onSuccess { msg = tr("고글 UI를 재시작했습니다.", "The goggles' UI restarted."); reloadNeeded = false }.onFailure { msg = tr("재시작 실패: ${it.message}", "Restart failed: ${it.message}") } }
                }) { Text(tr("고글 UI 재시작", "Restart goggles UI")) }
            }
        }
        if (msg.isNotEmpty() && s != null) Text(msg)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FieldEditor(f: SchemaField, value: String, onChange: (String) -> Unit) {
    when (f.type) {
        "bool" -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (value == "1") tr("켜짐", "On") else tr("꺼짐", "Off"), Modifier.weight(1f))
            Switch(checked = value == "1", onCheckedChange = { onChange(if (it) "1" else "0") })
        }
        "int" -> {
            val v = value.toIntOrNull() ?: f.defaultValue.toIntOrNull() ?: f.min
            Text("$v${f.unit}")
            if (f.max > f.min) {
                val step = f.step.coerceAtLeast(1)
                val steps = ((f.max - f.min) / step - 1).coerceIn(0, 200)
                Slider(value = v.toFloat(), valueRange = f.min.toFloat()..f.max.toFloat(), steps = steps,
                    onValueChange = { x -> onChange((f.min + Math.round((x - f.min) / step) * step).coerceIn(f.min, f.max).toString()) })
            } else OutlinedTextField(value, { onChange(it.filter { ch -> ch.isDigit() || ch == '-' }) }, Modifier.fillMaxWidth(), singleLine = true)
        }
        "enum" -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            f.options.forEach { o -> FilterChip(selected = value == o, onClick = { onChange(o) }, label = { Text(o) }) }
        }
        else -> {
            val secret = f.secret
            OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), singleLine = true,
                visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)
        }
    }
}
