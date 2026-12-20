// SPDX-License-Identifier: AGPL-3.0-or-later
// App shell: a bottom bar on phones, a navigation rail on tablets and landscape (window width
// class Medium or Expanded), so the same screens work at every size and orientation.
package org.tgcast.android.ui

import org.tgcast.android.Lang
import org.tgcast.android.tr
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

private val Teal = Color(0xFF0A7266)

@Composable
fun TgTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) darkColorScheme(primary = Color(0xFF5BD3C2), secondary = Color(0xFF8AB4F8))
                 else lightColorScheme(primary = Teal, secondary = Color(0xFF0B64A0))
    MaterialTheme(colorScheme = scheme) { Surface(Modifier.fillMaxSize()) { content() } }
}

enum class Tab(private val ko: String, private val en: String, val icon: ImageVector) {
    CAST("화면 전송", "Cast", Icons.Filled.Cast),
    MODS("모드", "Mods", Icons.Filled.Extension),
    LOGS("로그", "Logs", Icons.AutoMirrored.Filled.Article),
    SYSTEM("시스템", "System", Icons.Filled.Settings),
    ABOUT("정보", "About", Icons.Filled.Info);

    /** Read at drawing time, so the bar follows a language change at once. */
    val label: String get() = tr(ko, en)
}

@Composable
fun TgApp(width: WindowWidthSizeClass, onStartCast: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(Tab.CAST) }
    // A language change redraws the whole app: texts read in remembered lambdas (the navigation
    // labels) would otherwise keep the old language. The open tab stays.
    key(Lang.mode) { Shell(width, tab, { tab = it }, onStartCast) }
}

@Composable
private fun Shell(width: WindowWidthSizeClass, tab: Tab, onTab: (Tab) -> Unit, onStartCast: () -> Unit) {
    val wide = width != WindowWidthSizeClass.Compact
    val content: @Composable (Modifier) -> Unit = { m ->
        // on wide screens keep text lines readable: content at most 840 dp wide, centred
        Box(m.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 840.dp)) {
                when (tab) {
                    Tab.CAST -> CastScreen(wide, onStartCast)
                    Tab.MODS -> ModsScreen()
                    Tab.LOGS -> LogsScreen()
                    Tab.SYSTEM -> SystemScreen()
                    Tab.ABOUT -> AboutScreen()
                }
            }
        }
    }
    if (wide) {
        Row(Modifier.fillMaxSize().safeDrawingPadding()) {
            NavigationRail {
                Tab.entries.forEach { t ->
                    NavigationRailItem(selected = tab == t, onClick = { onTab(t) },
                        icon = { Icon(t.icon, null) }, label = { Text(t.label) })
                }
            }
            content(Modifier)
        }
    } else {
        Scaffold(bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(selected = tab == t, onClick = { onTab(t) },
                        icon = { Icon(t.icon, null) }, label = { Text(t.label) })
                }
            }
        }) { pad -> content(Modifier.padding(pad)) }
    }
}
