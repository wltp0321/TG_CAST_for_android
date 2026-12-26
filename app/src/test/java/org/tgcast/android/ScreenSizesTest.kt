// SPDX-License-Identifier: AGPL-3.0-or-later
// The screens at phone and tablet sizes, portrait and landscape, rendered on the JVM (Robolectric
// native graphics): checks that each layout composes and that its key controls are on screen, and
// writes PNGs to build/screens/ for a look. This is not a device test: touch, USB and MediaCodec
// still need a real phone or tablet.
package org.tgcast.android

import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.tgcast.android.bridge.Pose
import org.tgcast.android.bridge.SessionStats
import org.tgcast.android.cast.Cast
import org.tgcast.android.cast.CastPhase
import org.tgcast.android.cast.CastState
import org.tgcast.android.link.AppEntry
import org.tgcast.android.link.Status
import org.tgcast.android.link.Welcome
import org.tgcast.android.link.TgdInfo
import org.tgcast.android.link.InstalledMod
import org.tgcast.android.ui.TgApp
import org.tgcast.android.ui.TgTheme
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ScreenSizesTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @org.junit.Before fun korean() = Lang.force(Lang.Mode.KO)

    private fun widthClass(): WindowWidthSizeClass {
        val w = RuntimeEnvironment.getApplication().resources.configuration.screenWidthDp
        return when { w < 600 -> WindowWidthSizeClass.Compact; w < 840 -> WindowWidthSizeClass.Medium; else -> WindowWidthSizeClass.Expanded }
    }

    private fun streaming() {
        Goggles.showState(Conn.Connected(Welcome(2, "0.6.0"),
            Status("0.6.0", listOf(AppEntry("pcdisplay.app", "PC Display", 4242, true), AppEntry("screencast.app", "Screen Cast", 0, false)),
                TgdInfo(installed = true, version = "0.6.0", bootStart = true, usbActive = true, batterySoc = 87, charging = true,
                    sessionRunning = true, sessionMode = 1, healthy = true,
                    mods = listOf(InstalledMod("pcdisplay", "0.6.0", false), InstalledMod("sounds", "1.2.0", false))), 0)))
        Cast.update { CastState(CastPhase.STREAMING, tr("고글에 화면을 전송 중", "Casting the screen to the goggles"), "H.264 · c2.exynos.h264.encoder · 1920x1080@60 · 12 Mbps",
            SessionStats(59.8, 11.7, 38.0, 4.2, 0, 3, 1200), Pose(12.5f, -3.0f, 0.4f, 0, true, 1)) }
    }

    private fun shoot(name: String) {
        rule.waitForIdle()
        val dir = File("build/screens").apply { mkdirs() }
        // the window drawn by hand: captureToImage's redraw wait never completes under Robolectric
        val v = rule.activity.window.decorView
        val bmp = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bmp))
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun run(name: String) {
        streaming()
        rule.setContent { TgTheme { TgApp(widthClass(), onStartCast = {}) } }
        rule.onNodeWithText("전송 중지").assertExists()
        rule.onAllNodesWithText("화면 전송").fetchSemanticsNodes().let { assertTrue("navigation shown", it.isNotEmpty()) }
        shoot("$name-cast")
        rule.onNodeWithText("시스템").performClick()
        rule.onNodeWithText("재부팅").assertExists()
        shoot("$name-system")
        rule.onNodeWithText("모드").performClick()
        rule.onNodeWithText("PC Display").assertExists()
        shoot("$name-mods")
    }

    @Test @Config(qualifiers = "w393dp-h852dp-port-xxhdpi") fun phonePortrait() = run("phone-portrait")
    @Test @Config(qualifiers = "w852dp-h393dp-land-xxhdpi") fun phoneLandscape() = run("phone-landscape")
    @Test @Config(qualifiers = "w800dp-h1280dp-port-xhdpi") fun tabletPortrait() = run("tablet-portrait")
    @Test @Config(qualifiers = "w1280dp-h800dp-land-xhdpi") fun tabletLandscape() = run("tablet-landscape")
    @Test @Config(qualifiers = "w360dp-h640dp-port-mdpi") fun smallPhone() {
        Goggles.showState(Conn.NotTinkerglass)
        Cast.update { CastState() }
        rule.setContent { TgTheme { TgApp(widthClass(), onStartCast = {}) } }
        rule.onNodeWithText("tinkerglass USB 모드가 아님").assertExists()
        shoot("small-phone-not-tinkerglass")
    }

    /** English throughout, and switching the language redraws the screens at once. */
    @Test @Config(qualifiers = "w393dp-h852dp-port-xxhdpi") fun englishAndSwitching() {
        Lang.force(Lang.Mode.EN)
        streaming()
        rule.setContent { TgTheme { TgApp(widthClass(), onStartCast = {}) } }
        rule.onNodeWithText("Stop cast").assertExists()
        rule.onNodeWithText("Head tracking").assertExists()
        shoot("phone-portrait-cast-en")
        rule.onNodeWithText("About").performClick()
        rule.onNodeWithText("언어 / Language").assertExists()
        shoot("phone-portrait-about-en")
        rule.onNodeWithText("한국어").performClick()       // the picker itself, no restart
        // the page title and the tab label both switched
        rule.onAllNodesWithText("정보").assertCountEquals(2)
        rule.onNodeWithText("화면 전송").performClick()
        rule.onNodeWithText("전송 중지").assertExists()
        Lang.force(Lang.Mode.EN)
        rule.onNodeWithText("Stop cast").assertExists()
        assertTrue(tr("한", "en") == "en")
    }
}
