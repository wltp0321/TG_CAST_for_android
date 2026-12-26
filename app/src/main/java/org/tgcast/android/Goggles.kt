// SPDX-License-Identifier: AGPL-3.0-or-later
// The connection to the goggles, shared by the screens and the cast service: USB permission,
// the control link (control 0, as the web app uses it), and the goggles' status and events.
package org.tgcast.android

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.tgcast.android.link.ControlLink
import org.tgcast.android.link.LinkEvent
import org.tgcast.android.link.Role
import org.tgcast.android.link.Status
import org.tgcast.android.link.Topic
import org.tgcast.android.link.Welcome
import org.tgcast.android.usb.GogglesDevice
import org.tgcast.android.usb.TgUsb
import org.tgcast.android.usb.UsbInterfacePipe

sealed class Conn {
    data object NoDevice : Conn()
    data object NeedsPermission : Conn()
    data object PermissionDenied : Conn()
    data object Connecting : Conn()
    /** Plugged in, but not in the tinkerglass USB mode (stock mode, or the mods are not running). */
    data object NotTinkerglass : Conn()
    data class Connected(val welcome: Welcome, val status: Status?) : Conn()
    data class Failed(val message: String) : Conn()
}

object Goggles {
    const val CLIENT = "tgcast-android ${BuildConfig_VERSION}"
    private const val ACTION_PERMISSION = "org.tgcast.android.USB_PERMISSION"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var app: Context
    private lateinit var usb: UsbManager

    private val _conn = MutableStateFlow<Conn>(Conn.NoDevice)
    val conn: StateFlow<Conn> = _conn.asStateFlow()

    /** Bumped on a goggles event (settings changed elsewhere): screens reload what they show. */
    private val _configEpoch = MutableStateFlow(0)
    val configEpoch: StateFlow<Int> = _configEpoch.asStateFlow()

    @Volatile var device: GogglesDevice? = null; private set
    @Volatile var link: ControlLink? = null; private set
    private var connectJob: Job? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d: UsbDevice? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                                else @Suppress("DEPRECATION") i.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            when (i.action) {
                UsbManager.ACTION_USB_DEVICE_DETACHED -> if (d != null && TgUsb.isGoggles(d)) {
                    log(tr("Android: 고글 USB 분리됨 (케이블·OTG 전원 또는 고글 쪽 재연결)", "Android: goggles USB detached (cable, OTG power, or the goggles re-connected)"))
                    disconnect(Conn.NoDevice)
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> if (d != null && TgUsb.isGoggles(d)) { log(tr("Android: 고글 USB 연결됨", "Android: goggles USB attached")); connect() }
                ACTION_PERMISSION -> {
                    if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) connect()
                    else { log(tr("USB 권한 거부됨", "USB permission denied")); _conn.value = Conn.PermissionDenied }
                }
            }
        }
    }

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        usb = app.getSystemService(UsbManager::class.java)
        val f = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(ACTION_PERMISSION)
        }
        ContextCompat.registerReceiver(app, receiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        connect()
    }

    /** Find the goggles, ask for USB access if needed, open the control link. */
    fun connect() {
        if (connectJob?.isActive == true) return
        connectJob = scope.launch {
            if (link != null && _conn.value is Conn.Connected) return@launch
            val d = TgUsb.find(usb)
            if (d == null) { _conn.value = Conn.NoDevice; return@launch }
            if (!usb.hasPermission(d)) {
                _conn.value = Conn.NeedsPermission
                val pi = PendingIntent.getBroadcast(app, 0, Intent(ACTION_PERMISSION).setPackage(app.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
                usb.requestPermission(d, pi)
                return@launch
            }
            if (!TgUsb.inTinkerglassMode(d)) { _conn.value = Conn.NotTinkerglass; return@launch }
            _conn.value = Conn.Connecting
            try {
                val c = usb.openDevice(d) ?: throw java.io.IOException(tr("USB 장치를 열 수 없습니다", "cannot open the USB device"))
                val dev = GogglesDevice(d, c) { log(it) }
                val pipe: UsbInterfacePipe = dev.openLink()
                val l = ControlLink(pipe) { ev -> onEvent(ev) }
                val w = l.hello(Role.WEB_APP, CLIENT)
                runCatching { l.subscribe(listOf(Topic.STATUS, Topic.CONFIG)) }
                device = dev; link = l
                _conn.value = Conn.Connected(w, runCatching { l.status() }.getOrNull())
                log(tr("고글 연결됨 (tinkerglass ${w.version})", "Goggles connected (tinkerglass ${w.version})"))
            } catch (e: Exception) {
                log(tr("연결 실패: ${e.message}", "connection failed: ${e.message}"))
                closeQuietly()
                _conn.value = Conn.Failed(e.message ?: e.toString())
            }
        }
    }

    private fun onEvent(ev: LinkEvent) {
        when (ev) {
            is LinkEvent.Closing -> {
                log(tr("제어 링크 끊김: ${ev.reason}", "control link lost: ${ev.reason}"))
                // the session ended or the cable went: try again shortly (the goggles may re-enumerate)
                disconnect(Conn.Failed(tr("고글 연결이 끊겼습니다: ${ev.reason}", "The goggles disconnected: ${ev.reason}")))
                // a UI reload or a session restart takes a few seconds before the link answers again
                scope.launch {
                    repeat(15) {
                        delay(2000)
                        if (_conn.value is Conn.Connected || _conn.value is Conn.NoDevice) return@launch
                        connect()
                        connectJob?.join()
                    }
                }
            }
            LinkEvent.StatusChanged -> refreshStatus()
            is LinkEvent.ConfigChanged -> _configEpoch.value++
            is LinkEvent.StreamClosed -> log(tr("고글이 스트림 ${ev.channel}을 닫음: ${ev.reason}", "the goggles closed stream ${ev.channel}: ${ev.reason}"))
            is LinkEvent.Log -> {}
        }
    }

    /** Connection events with the time, shown in the app (and shareable) to tell why a link dropped. */
    fun log(line: String) = org.tgcast.android.cast.Cast.log(line)

    /** For screenshots and tests only: show a state without goggles. */
    internal fun showState(c: Conn) { _conn.value = c }

    fun refreshStatus() {
        scope.launch {
            val l = link ?: return@launch
            val cur = _conn.value as? Conn.Connected ?: return@launch
            runCatching { l.status() }.onSuccess { _conn.value = cur.copy(status = it) }
        }
    }

    private fun closeQuietly() {
        runCatching { link?.close() }
        runCatching { device?.close() }
        link = null; device = null
    }

    fun disconnect(state: Conn = Conn.NoDevice) {
        closeQuietly()
        _conn.value = state
    }

    /** Run a link call off the main thread; errors come back as a failed Result. */
    suspend fun <T> call(f: (ControlLink) -> T): Result<T> = withContext(Dispatchers.IO) {
        val l = link ?: return@withContext Result.failure(IllegalStateException(tr("고글이 연결되어 있지 않습니다", "the goggles are not connected")))
        runCatching { f(l) }
    }
}

const val BuildConfig_VERSION = "0.3.0"
