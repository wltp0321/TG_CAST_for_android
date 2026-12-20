// SPDX-License-Identifier: AGPL-3.0-or-later
package org.tgcast.android.ui

import org.tgcast.android.Lang
import org.tgcast.android.tr
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.core.content.ContextCompat
import org.tgcast.android.Goggles
import org.tgcast.android.cast.Cast

class MainActivity : ComponentActivity() {
    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK && r.data != null) Cast.start(this, r.resultCode, r.data!!)
        else Toast.makeText(this, tr("화면 캡처 권한이 거부되어 전송을 시작하지 않았습니다", "Screen capture was declined, so the cast did not start"), Toast.LENGTH_LONG).show()
    }
    private val notifLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { askProjection() }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Lang.init(this)
        Goggles.init(this)
        handle(intent)
        setContent {
            val size = calculateWindowSizeClass(this)
            TgTheme { TgApp(size.widthSizeClass, onStartCast = ::startCast) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(i: Intent?) {
        if (i?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) Goggles.connect()
        // "다시 시작" in the notification after Android stopped the capture: ask for consent again
        if (i?.action == ACTION_RESTART_CAST) { i.action = null; startCast() }
    }

    companion object { const val ACTION_RESTART_CAST = "org.tgcast.android.RESTART_CAST" }

    override fun onResume() {
        super.onResume()
        Cast.log(tr("앱 화면: 다시 보임", "app screen: visible again"))
        Goggles.connect()
    }

    override fun onPause() {
        Cast.log(tr("앱 화면: 가려짐/다른 앱으로 전환", "app screen: hidden / switched to another app"))
        super.onPause()
    }

    // focus moving to another window (split screen, pop-up, notification panel, dialog)
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        Cast.log(if (hasFocus) tr("앱 창: 포커스 받음", "app window: got focus") else tr("앱 창: 포커스 잃음", "app window: lost focus"))
    }

    /** Notification permission first (Android 13+: the cast's ongoing notification), then the capture consent. */
    private fun startCast() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        else askProjection()
    }

    private fun askProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        // Android 14+: offer only "entire screen". With "a single app" only that app is captured
        // (TG Cast itself, usually), so switching to another app left the goggles without a picture
        // and on some versions ended the capture.
        val intent = if (Build.VERSION.SDK_INT >= 34)
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        else mpm.createScreenCaptureIntent()
        projectionLauncher.launch(intent)
    }
}
