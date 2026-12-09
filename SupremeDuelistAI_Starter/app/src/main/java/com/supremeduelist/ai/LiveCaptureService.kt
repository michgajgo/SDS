package com.supremeduelist.ai

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.hypot

data class LiveStatus(
    val running: Boolean = false,
    val autoTouchEnabled: Boolean = false,
    val startSideRight: Boolean = true,
    val myLockedColor: Int? = null,
    val enemyLockedColor: Int? = null,
    val joyCenterX: Float = 0.85f,
    val joyCenterY: Float = 0.78f,
    val myPos: CharacterPoint? = null,
    val enemyPos: CharacterPoint? = null,
    val myDetectedWeapon: String? = null,
    val myWeaponClass: String? = null,
    val myWeaponTop3: String? = null,
    val enemyDetectedWeapon: String? = null,
    val enemyWeaponClass: String? = null,
    val enemyWeaponTop3: String? = null,
    val decision: AiDecision? = null,
    val latencyMs: Long = 0L,
    val myWeaponId: Int? = null,
    val enemyWeaponId: Int? = null,
    val statusNote: String = "대기 중"
)

object LiveArenaState {
    private val _status = MutableStateFlow(LiveStatus())
    val status = _status.asStateFlow()

    fun update(transform: (LiveStatus) -> LiveStatus) {
        _status.value = transform(_status.value)
    }

    fun setAutoTouch(enabled: Boolean) {
        _status.value = _status.value.copy(autoTouchEnabled = enabled)
        if (!enabled) TouchBridge.instance?.stopStickmanInput()
    }

    fun setJoyCenter(joyX: Float, joyY: Float) {
        _status.value = _status.value.copy(
            joyCenterX = joyX.coerceIn(0.06f, 0.94f),
            joyCenterY = joyY.coerceIn(0.20f, 0.92f)
        )
    }

    fun setWeapons(myId: Int?, enemyId: Int?) {
        _status.value = _status.value.copy(myWeaponId = myId, enemyWeaponId = enemyId)
    }

    fun setStartSideAndJoy(startSideRight: Boolean, joyX: Float, joyY: Float) {
        _status.value = _status.value.copy(
            startSideRight = startSideRight,
            joyCenterX = joyX,
            joyCenterY = joyY,
            myLockedColor = null,
            enemyLockedColor = null
        )
    }

    fun swapLockedColors() {
        val cur = _status.value
        _status.value = cur.copy(
            myLockedColor = cur.enemyLockedColor,
            enemyLockedColor = cur.myLockedColor,
            myDetectedWeapon = cur.enemyDetectedWeapon,
            enemyDetectedWeapon = cur.myDetectedWeapon,
            myWeaponClass = cur.enemyWeaponClass,
            enemyWeaponClass = cur.myWeaponClass,
            myWeaponTop3 = cur.enemyWeaponTop3,
            enemyWeaponTop3 = cur.myWeaponTop3
        )
    }

    fun resetLockedColors() {
        _status.value = _status.value.copy(
            myLockedColor = null,
            enemyLockedColor = null,
            myDetectedWeapon = null,
            enemyDetectedWeapon = null,
            myWeaponClass = null,
            enemyWeaponClass = null,
            myWeaponTop3 = null,
            enemyWeaponTop3 = null,
            statusNote = "경기 시작 전 좌우 색깔을 다시 읽는 중..."
        )
    }
}

class LiveCaptureService : Service() {
    companion object {
        const val ACTION_START = "com.supremeduelist.ai.START_LIVE"
        const val ACTION_STOP = "com.supremeduelist.ai.STOP_LIVE"
        const val EXTRA_CODE = "resultCode"
        const val EXTRA_DATA = "resultData"
        private const val CHANNEL_ID = "sds_live_capture"
        private const val NOTIF_ID = 4102
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var lastAnalyzedAt = 0L
    private var prevMe: StickmanCandidate? = null
    private var prevEnemy: StickmanCandidate? = null
    private var prevTime = 0L
    private val myWeaponVotes = WeaponVoteTracker()
    private val enemyWeaponVotes = WeaponVoteTracker()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            stopSelf()
            return START_NOT_STICKY
        }

        val code = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_DATA)
        }

        if (code != Activity.RESULT_OK || data == null) {
            LiveArenaState.update { it.copy(running = false, autoTouchEnabled = false, statusNote = "화면 공유 권한이 필요해요.") }
            stopSelf()
            return START_NOT_STICKY
        }

        startInForeground()
        startProjection(code, data)
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "실시간 AI 연습 인식", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val stopIntent = Intent(this, LiveCaptureService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this, 2, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notif = builder
            .setContentTitle("Supreme Duelist AI 실행 중")
            .setContentText("색깔 기반 실시간 추적 · 알림에서 즉시 중지할 수 있어요.")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openPending)
            .addAction(Notification.Action.Builder(null, "즉시 중지", stopPending).build())
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun startProjection(code: Int, data: Intent) {
        stopCapture()
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mgr.getMediaProjection(code, data) ?: run {
            LiveArenaState.update { it.copy(running = false, statusNote = "화면 공유를 시작하지 못했어요.") }
            stopSelf()
            return
        }
        projection = proj
        myWeaponVotes.reset()
        enemyWeaponVotes.reset()

        val dm = resources.displayMetrics
        val scale = minOf(1f, 384f / maxOf(dm.widthPixels, dm.heightPixels))
        val capW = (dm.widthPixels * scale).toInt().coerceAtLeast(160)
        val capH = (dm.heightPixels * scale).toInt().coerceAtLeast(160)

        val thread = HandlerThread("sds-live-vision").apply { start() }
        val handler = Handler(thread.looper)
        workerThread = thread
        workerHandler = handler

        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopCapture()
                stopSelf()
            }
        }, handler)

        val reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.elapsedRealtime()
                if (now - lastAnalyzedAt < 140L) return@setOnImageAvailableListener
                lastAnalyzedAt = now

                val plane = img.planes[0]
                val rowStride = plane.rowStride
                val pixelStride = plane.pixelStride
                val rowPadding = rowStride - pixelStride * capW
                val bmp = Bitmap.createBitmap(capW + rowPadding / pixelStride, capH, Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(plane.buffer)
                val cropped = if (bmp.width != capW) {
                    Bitmap.createBitmap(bmp, 0, 0, capW, capH).also { bmp.recycle() }
                } else bmp

                processLiveFrame(cropped, now)
                cropped.recycle()
            } finally {
                img.close()
            }
        }, handler)

        virtualDisplay = proj.createVirtualDisplay(
            "sds-live-display",
            capW,
            capH,
            dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )
        LiveArenaState.update { it.copy(running = true, statusNote = "경기 시작 전 좌우 색깔 인식 대기 중...") }
    }

    private fun processLiveFrame(bitmap: Bitmap, now: Long) {
        val cands = findStickmanCandidates(bitmap).take(12)
        var state = LiveArenaState.status.value
        val weapons = WeaponRepository.load(this)

        val topPair = pickTwoStickmen(cands)
        var myColor = state.myLockedColor
        var enemyColor = state.enemyLockedColor

        // 1) Pre-match / initial color lock: read left & right stickman colors once and lock them!
        if (topPair != null && (myColor == null || enemyColor == null)) {
            val (a, b) = topPair
            val leftCand = if (a.point.x <= b.point.x) a else b
            val rightCand = if (a.point.x <= b.point.x) b else a
            myColor = if (state.startSideRight) rightCand.rgb else leftCand.rgb
            enemyColor = if (state.startSideRight) leftCand.rgb else rightCand.rgb
            LiveArenaState.update {
                it.copy(myLockedColor = myColor, enemyLockedColor = enemyColor)
            }
            state = LiveArenaState.status.value
            myWeaponVotes.reset()
            enemyWeaponVotes.reset()
        }

        // 2) Throughout combat: identify player vs enemy by LOCKED BODY COLOR (independent of left/right!)
        val (me, enemy) = when {
            topPair != null && myColor != null && enemyColor != null -> {
                val (a, b) = topPair
                val costAB = rgbDist(a.rgb, myColor) + rgbDist(b.rgb, enemyColor)
                val costBA = rgbDist(b.rgb, myColor) + rgbDist(a.rgb, enemyColor)

                // Add gentle motion tie-breaker only if both colors are nearly identical
                val motionBias = if (prevMe != null && prevEnemy != null && abs(costAB - costBA) < 40) {
                    val stayDist = hypot(a.point.x - prevMe!!.point.x, a.point.y - prevMe!!.point.y) +
                        hypot(b.point.x - prevEnemy!!.point.x, b.point.y - prevEnemy!!.point.y)
                    val swapDist = hypot(b.point.x - prevMe!!.point.x, b.point.y - prevMe!!.point.y) +
                        hypot(a.point.x - prevEnemy!!.point.x, a.point.y - prevEnemy!!.point.y)
                    if (swapDist + 0.04f < stayDist) 60 else -60
                } else 0

                if (costBA + motionBias < costAB) b to a else a to b
            }
            // If only 1 stickman is visible, still identify who it is by locked color!
            cands.isNotEmpty() && myColor != null && enemyColor != null -> {
                val best = cands.first()
                if (rgbDist(best.rgb, myColor) <= rgbDist(best.rgb, enemyColor)) best to null else null to best
            }
            else -> null to null
        }

        val rawMyWeapon = WeaponRecognizer.identifyNearCharacter(this, bitmap, me?.point, myColor ?: me?.rgb)
        val rawEnemyWeapon = WeaponRecognizer.identifyNearCharacter(this, bitmap, enemy?.point, enemyColor ?: enemy?.rgb)
        val autoMyWeapon = myWeaponVotes.update(rawMyWeapon)
        val autoEnemyWeapon = enemyWeaponVotes.update(rawEnemyWeapon)

        val myWeapon = weapons.find { it.id == state.myWeaponId } ?: autoMyWeapon?.weapon
        val enemyWeapon = weapons.find { it.id == state.enemyWeaponId } ?: autoEnemyWeapon?.weapon

        val dtSec = ((now - prevTime).coerceAtLeast(100L)) / 1000f
        val myVx = if (me != null && prevMe != null) (me.point.x - prevMe!!.point.x) / dtSec else 0f
        val myVy = if (me != null && prevMe != null) (me.point.y - prevMe!!.point.y) / dtSec else 0f
        val enVx = if (enemy != null && prevEnemy != null) (enemy.point.x - prevEnemy!!.point.x) / dtSec else 0f
        val enVy = if (enemy != null && prevEnemy != null) (enemy.point.y - prevEnemy!!.point.y) / dtSec else 0f

        if (me != null) prevMe = me
        if (enemy != null) prevEnemy = enemy
        prevTime = now

        val decision = AiDecisionEngine.decide(
            CombatSnapshot(
                myPos = me?.point,
                enemyPos = enemy?.point,
                myVelocityX = myVx,
                myVelocityY = myVy,
                enemyVelocityX = enVx,
                enemyVelocityY = enVy,
                myHpRatio = me?.let { estimateHpBarAbove(bitmap, it.point) },
                enemyHpRatio = enemy?.let { estimateHpBarAbove(bitmap, it.point) },
                myWeapon = myWeapon,
                enemyWeapon = enemyWeapon,
                nowMs = now
            )
        )

        val latency = SystemClock.elapsedRealtime() - now
        LiveArenaState.update {
            it.copy(
                myPos = me?.point,
                enemyPos = enemy?.point,
                myDetectedWeapon = autoMyWeapon?.weapon?.nameKo,
                myWeaponClass = autoMyWeapon?.shapeClass,
                myWeaponTop3 = autoMyWeapon?.topCandidates?.joinToString(" · ") { (w, c) -> "${w.nameKo} ${(c * 100).toInt()}%" },
                enemyDetectedWeapon = autoEnemyWeapon?.weapon?.nameKo,
                enemyWeaponClass = autoEnemyWeapon?.shapeClass,
                enemyWeaponTop3 = autoEnemyWeapon?.topCandidates?.joinToString(" · ") { (w, c) -> "${w.nameKo} ${(c * 100).toInt()}%" },
                decision = decision,
                latencyMs = latency,
                statusNote = when {
                    me != null && enemy != null && myColor != null -> "색깔 잠금 추적 중 (${latency}ms)"
                    me != null || enemy != null -> "1명만 화면에 보임 · 색깔로 구분 중 (${latency}ms)"
                    else -> "스틱맨 탐색 중 (${latency}ms)"
                }
            )
        }

        if (state.autoTouchEnabled && me != null && enemy != null) {
            TouchBridge.instance?.updateStickmanTarget(
                centerXNorm = state.joyCenterX,
                centerYNorm = state.joyCenterY,
                joyX = decision.joyX,
                joyY = decision.joyY,
                releaseSkillNow = decision.shouldReleaseSkill
            )
        } else {
            TouchBridge.instance?.stopStickmanInput()
        }
    }

    private fun rgbDist(a: Int, b: Int): Int {
        val dr = abs(((a shr 16) and 255) - ((b shr 16) and 255))
        val dg = abs(((a shr 8) and 255) - ((b shr 8) and 255))
        val db = abs((a and 255) - (b and 255))
        return dr + dg + db
    }

    private fun pickTwoStickmen(cands: List<StickmanCandidate>): Pair<StickmanCandidate, StickmanCandidate>? {
        val strong = cands.filter { it.quality >= 3.1f }
        val first = strong.firstOrNull() ?: return null
        val second = strong.firstOrNull { hypot(it.point.x - first.point.x, it.point.y - first.point.y) >= 0.08f } ?: return null
        return first to second
    }

    private fun stopCapture() {
        TouchBridge.instance?.stopStickmanInput()
        LiveArenaState.update { it.copy(running = false, autoTouchEnabled = false, statusNote = "중지됨") }
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        projection?.stop()
        projection = null
        workerThread?.quitSafely()
        workerThread = null
        workerHandler = null
        prevMe = null
        prevEnemy = null
        myWeaponVotes.reset()
        enemyWeaponVotes.reset()
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }
}
