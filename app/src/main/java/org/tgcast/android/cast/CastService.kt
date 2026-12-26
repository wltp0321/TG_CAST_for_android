// SPDX-License-Identifier: AGPL-3.0-or-later
// The cast: a foreground service (Android requires one for MediaProjection) that runs the encoder
// and one bridge session at a time. If the USB link drops, the capture keeps running and the
// service starts a new bridge session when the goggles are back (automatic reconnect), so no new
// screen-capture consent is needed.
package org.tgcast.android.cast

import org.tgcast.android.Lang
import org.tgcast.android.tr
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.tgcast.android.Conn
import org.tgcast.android.Goggles
import org.tgcast.android.R
import org.tgcast.android.bridge.BridgeInfo
import org.tgcast.android.bridge.BridgeSession
import org.tgcast.android.bridge.Pose
import org.tgcast.android.bridge.SessionStats
import org.tgcast.android.link.RequestBody
import org.tgcast.android.ui.MainActivity

enum class CastPhase { IDLE, STARTING, STREAMING, RECONNECTING, ERROR }

data class CastState(
    val phase: CastPhase = CastPhase.IDLE,
    val message: String = "",
    val encoder: String = "",
    val stats: SessionStats? = null,
    val pose: Pose? = null,
    val info: BridgeInfo? = null,
    val log: List<String> = emptyList(),
)

object Cast {
    private val _state = MutableStateFlow(CastState())
    val state: StateFlow<CastState> = _state.asStateFlow()
    internal fun update(f: (CastState) -> CastState) { _state.value = f(_state.value) }
    private val clock = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT)
    /** Every line carries the time, so goggles messages, focus changes and drops line up. */
    fun log(line: String) {
        val t = synchronized(clock) { clock.format(java.util.Date()) }
        update { it.copy(log = (it.log + "$t $line").takeLast(400)) }
    }

    @Volatile internal var service: CastService? = null

    fun start(c: Context, resultCode: Int, data: Intent) {
        val i = Intent(c, CastService::class.java).putExtra("code", resultCode).putExtra("data", data)
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
    }
    fun stop(c: Context) { service?.stopCast(tr("사용자가 중지함", "Stopped by the user")) ?: update { CastState() } }
    fun setHeadTracking(on: Boolean) { service?.session?.setHeadTracking(on) }
    fun recenter() { service?.session?.recenter() }
    fun setBitrate(mbps: Int) { service?.encoder?.setBitrate(mbps) }
}

class CastService : Service() {
    companion object { const val ACTION_STOP = "org.tgcast.android.STOP_CAST" }

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    internal var encoder: ScreenEncoder? = null
    @Volatile internal var session: BridgeSession? = null
    private lateinit var settings: CastSettings
    @Volatile private var stopping = false
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { Cast.service?.stopCast(tr("알림에서 중지함", "Stopped from the notification")); return START_NOT_STICKY }
        if (intent == null || Cast.service != null) return START_NOT_STICKY
        getSystemService(NotificationManager::class.java).cancel(2)
        Cast.service = this
        Lang.init(this)
        settings = CastSettings.load(this)
        startInForeground(tr("화면 전송 준비 중", "Preparing the cast"))
        Cast.update { CastState(phase = CastPhase.STARTING, message = tr("화면 캡처를 시작합니다", "Starting screen capture"), log = it.log) }
        Cast.log(tr("---- 전송 시작 ----", "---- cast started ----"))

        val code = intent.getIntExtra("code", 0)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("data", Intent::class.java)
                            else @Suppress("DEPRECATION") intent.getParcelableExtra("data")
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val p = data?.let { runCatching { mpm.getMediaProjection(code, it) }.getOrNull() }
        if (p == null) { fail(tr("화면 캡처 권한을 받지 못했습니다", "Screen capture permission was not granted")); return START_NOT_STICKY }
        projection = p
        // required before createVirtualDisplay since Android 14; the user may also stop it from the system UI
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (!stopping) {
                    stopCast(tr("Android가 화면 공유를 중지했습니다. 알림의 '다시 시작'을 누르세요.", "Android stopped screen sharing. Tap 'Start again' in the notification."), error = true)
                    notifyStopped()
                }
            }
            // Android 14+: what is captured went off screen (only with single-app sharing)
            override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
                if (!isVisible) Cast.log(tr("공유 중인 화면이 보이지 않습니다: 전송을 중지하고 '전체 화면'으로 다시 시작하세요", "The shared content is not visible: stop the cast and start again with 'Entire screen'"))
            }
        }, main)
        acquireWakeLock()

        try {
            encoder = ScreenEncoder(p, settings, resources.displayMetrics.densityDpi,
                onAccessUnit = { key, au -> onAccessUnit(key, au) },
                onError = { msg -> stopCast(msg, error = true) }).also { it.start() }
        } catch (e: Exception) {
            fail(e.message ?: tr("인코더를 시작할 수 없습니다", "cannot start the encoder")); return START_NOT_STICKY
        }
        val enc = encoder!!
        Cast.update { it.copy(encoder = "${enc.choice?.name} · ${enc.encoderName} · 1920x1080@${settings.fps} · ${settings.bitrateMbps} Mbps") }
        worker = Thread({ sessionLoop() }, "cast-session").apply { start() }
        return START_NOT_STICKY
    }

    private fun onAccessUnit(key: Boolean, au: ByteArray) {
        val s = session
        if (s == null || !s.running) return
        if (!s.sendVideo(BridgeSession.nowUs(), key, au) && s.needsKeyframe) encoder?.requestKeyFrame()
    }

    /** Connect a bridge session; after a loss, wait for the goggles and connect again. */
    private fun sessionLoop() {
        var first = true
        var quickRetries = 0      // failures in a session's first seconds, retried even without auto reconnect
        var startedAt = 0L
        while (!stopping) {
            if (!first) {
                val quick = System.currentTimeMillis() - startedAt < 8000
                if (quick && quickRetries < 2) {
                    quickRetries++
                    Goggles.log(tr("시작 직후 끊겨 다시 시도합니다 ($quickRetries/2)", "Dropped right after starting; trying again ($quickRetries/2)"))
                    Thread.sleep(1500)   // the goggles' previous session lets go of the display
                } else if (!settings.autoReconnect) { stopCast(tr("고글 연결이 끊겼습니다", "The goggles disconnected"), error = true); return }
                Cast.update { it.copy(phase = CastPhase.RECONNECTING, message = tr("고글에 다시 연결하는 중", "Reconnecting to the goggles")) }
                Goggles.log(tr("전송 재연결 시도", "trying to reconnect the cast"))
                notifyText(tr("재연결 대기 중", "Waiting to reconnect"))
                if (!waitForGoggles(120_000)) { stopCast(tr("2분 안에 고글이 다시 연결되지 않아 전송을 끝냈습니다", "The goggles did not come back within 2 minutes; the cast was stopped"), error = true); return }
            }
            first = false
            startedAt = System.currentTimeMillis()
            try {
                connectBridge()
            } catch (e: Exception) {
                if (stopping) return
                Goggles.log(tr("전송 연결 실패: ${e.message}", "cast connection failed: ${e.message}"))
                if (!settings.autoReconnect) { stopCast(e.message ?: tr("연결 실패", "Connection failed"), error = true); return }
                Thread.sleep(2000)
                continue
            }
            // stream until the session ends
            var tick = 0
            while (!stopping && session?.running == true) {
                Thread.sleep(1000)
                session?.let { s ->
                    val st = s.stats()
                    Cast.update { it.copy(stats = st) }
                    // every 5 s: shows when frames stop coming even if nothing reports an error
                    if (++tick % 5 == 0) Cast.log(tr("상태: %.0f fps, %.1f Mbps, 지연 %s, 버림 고글 %d/폰 %d", "status: %.0f fps, %.1f Mbps, latency %s, dropped goggles %d/phone %d").format(st.fps, st.mbps,
                        st.sendToShownP50Ms?.let { "%.0f ms".format(it) } ?: "-", st.droppedOnGoggles, st.droppedHere))
                }
            }
            if (!stopping) Goggles.log(tr("전송 세션이 끝났습니다", "cast session ended"))
            session = null
        }
    }

    private fun waitForGoggles(ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (!stopping && System.currentTimeMillis() < end) {
            if (Goggles.conn.value is Conn.Connected && Goggles.link != null) return true
            if (Goggles.conn.value !is Conn.Connecting) Goggles.connect()
            Thread.sleep(1000)
        }
        return false
    }

    private fun connectBridge() {
        if (Goggles.link == null) {
            Goggles.connect()
            if (!waitForGoggles(15_000)) throw IllegalStateException(when (Goggles.conn.value) {
                Conn.NoDevice -> tr("고글이 연결되어 있지 않습니다", "the goggles are not connected")
                Conn.NotTinkerglass -> tr("고글이 tinkerglass USB 모드가 아닙니다", "the goggles are not in the tinkerglass USB mode")
                Conn.NeedsPermission, Conn.PermissionDenied -> tr("USB 사용 권한이 필요합니다", "USB permission is needed")
                else -> tr("고글에 연결할 수 없습니다", "cannot connect to the goggles")
            })
        }
        val link = Goggles.link ?: throw IllegalStateException(tr("고글 연결 없음", "no goggles connection"))
        Cast.update { it.copy(phase = CastPhase.STARTING, message = tr("고글에서 PC Display 브리지를 시작하는 중", "Starting the PC Display bridge on the goggles")) }
        // A session bridge (-1: exits with this stream) through the control link, replacing a
        // running one, as the web app's panel does. It answers once the bridge listens for its
        // stream; the stream then reaches exactly that process (its pid).
        val launched = link.launch(RequestBody.Launch("pcdisplay", listOf("-1"), replace = true, readyTimeoutMs = 15_000))
        if (launched.pid == 0) throw IllegalStateException(tr("PC Display 브리지가 시작되지 않았습니다 (PC Display 모드가 설치되어 있나요?)",
            "the PC Display bridge did not start (is the PC Display mod installed?)"))
        val pipe = link.openStream("pcdisplay", launched.pid)
        Goggles.log(tr("PC Display 브리지 pid ${launched.pid}, 스트림 채널 ${pipe.channel}", "PC Display bridge pid ${launched.pid}, stream channel ${pipe.channel}"))
        val enc = encoder ?: throw IllegalStateException(tr("인코더 없음", "no encoder"))
        val s = BridgeSession(pipe, enc.choice!!.codec, object : BridgeSession.Listener {
            override fun onPose(p: Pose) = Cast.update { it.copy(pose = p) }
            override fun onLog(line: String) = Cast.log(tr("고글: $line", "goggles: $line"))
            override fun onInfo(info: BridgeInfo) = Cast.update { it.copy(info = info) }
            override fun onEnded(reason: String) { Goggles.log(reason) }
        })
        try { s.start() } catch (e: Exception) { runCatching { pipe.close() }; throw e }
        session = s
        if (settings.headTracking) s.setHeadTracking(true)
        enc.requestKeyFrame(force = true)
        Cast.update { it.copy(phase = CastPhase.STREAMING, message = tr("고글에 화면을 전송 중", "Casting the screen to the goggles")) }
        notifyText(tr("고글에 화면 전송 중", "Casting to the goggles"))
    }

    // Keeps the encoder and USB threads running at full speed while another app is in front or the
    // screen dims (some makers throttle background apps even with a foreground service)
    private var wakeLock: PowerManager.WakeLock? = null
    private fun acquireWakeLock() {
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tgcast:cast").apply { setReferenceCounted(false); acquire(12 * 60 * 60 * 1000L) }
    }

    fun stopCast(reason: String, error: Boolean = false) {
        if (stopping) return
        stopping = true
        Cast.log(tr("전송 종료: $reason", "cast ended: $reason"))
        runCatching { wakeLock?.release() }
        Thread {
            runCatching { session?.stop() }
            session = null
            runCatching { encoder?.stop() }
            runCatching { projection?.stop() }
            encoder = null; projection = null
            Cast.update { CastState(phase = if (error) CastPhase.ERROR else CastPhase.IDLE, message = reason, log = it.log) }
            Cast.service = null
            main.post {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }.start()
    }

    private fun fail(msg: String) {
        Cast.update { CastState(phase = CastPhase.ERROR, message = msg, log = it.log) }
        Cast.log(tr("전송 시작 실패: $msg", "cast start failed: $msg"))
        Cast.service = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (!stopping) stopCast(tr("서비스 종료", "Service ended"))
        super.onDestroy()
    }

    // ---- notification ----
    private val channel = "cast"
    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(channel) == null)
            nm.createNotificationChannel(NotificationChannel(channel, tr("화면 전송", "Cast"), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_launcher_fg).setContentTitle("TG Cast").setContentText(text)
            .setOngoing(true).setContentIntent(open)
            .addAction(0, tr("전송 중지", "Stop cast"), PendingIntent.getService(this, 3,
                Intent(this, CastService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE))
            .build()
    }

    /** After Android ended the capture: a notification that brings the consent dialog back. */
    private fun notifyStopped() {
        val restart = PendingIntent.getActivity(this, 2,
            Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_RESTART_CAST)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_launcher_fg).setContentTitle(tr("TG Cast: 화면 전송이 중지됨", "TG Cast: cast stopped"))
            .setContentText(tr("Android가 화면 공유를 끝냈습니다. 눌러서 다시 시작", "Android ended screen sharing. Tap to start again"))
            .setAutoCancel(true).setContentIntent(restart).addAction(0, tr("다시 시작", "Start again"), restart).build()
        runCatching { getSystemService(NotificationManager::class.java).notify(2, n) }
    }

    private fun startInForeground(text: String) {
        ServiceCompat.startForeground(this, 1, notification(text),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0)
    }

    private fun notifyText(text: String) {
        runCatching { getSystemService(NotificationManager::class.java).notify(1, notification(text)) }
    }
}
