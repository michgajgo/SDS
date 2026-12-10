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
import java.nio.ByteBuffer

data class LiveStatus(
    val running: Boolean = false,
    val autoTouchEnabled: Boolean = false,
    val startSideRight: Boolean = true,
    val myLockedColor: Int? = null,
    val enemyLockedColor: Int? = null,
    val myPos: CharacterPoint? = null,
    val enemyPos: CharacterPoint? = null,
    val myDetectedWeapon: String? = null,
    val myWeaponClass: String? = null,
    val myWeaponTop3: String? = null,
    val enemyDetectedWeapon: String? = null,
    val enemyWeaponClass: String? = null,
    val enemyWeaponTop3: String? = null,
    val observedEquipment:String?=null,
    val padStatus:String="조이스틱 탐색 대기",
    val decision: AiDecision? = null,
    val latencyMs: Long = 0L,
    val myWeaponId: Int? = null,
    val enemyWeaponId: Int? = null,
    val statusNote: String = "대기 중"
)

object LiveArenaState {
    private val _status = MutableStateFlow(LiveStatus())
    val status = _status.asStateFlow()

    @Synchronized fun update(transform: (LiveStatus) -> LiveStatus) {
        _status.value = transform(_status.value)
    }

    @Synchronized fun setAutoTouch(enabled: Boolean) {
        _status.value = _status.value.copy(autoTouchEnabled = enabled)
        if (!enabled) TouchBridge.instance?.stopStickmanInput()
    }

    @Synchronized fun setWeapons(myId: Int?, enemyId: Int?) {
        _status.value = _status.value.copy(myWeaponId = myId, enemyWeaponId = enemyId)
    }

    @Synchronized fun setStartSide(startSideRight: Boolean) {
        _status.value = _status.value.copy(
            startSideRight = startSideRight,
            myLockedColor = null,
            enemyLockedColor = null
        )
    }

    @Synchronized fun swapLockedColors() {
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

    @Synchronized fun resetLockedColors() {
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
        // In-process instrumentation can inspect its OWN test surface. No app screen registers
        // a listener; screen pixels are never logged, written to disk, or sent by the service.
        @Volatile internal var frameProbe:((Bitmap)->Unit)?=null
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var lastAnalyzedAt = 0L
    private var lastWeaponAt = 0L
    private var lastSkillAt = 0L
    private val detector=HudPad()
    private val jumpHold=JumpHold()
    private val padSettings by lazy { PadStore(this) }
    private var hudPixels=IntArray(0)
    private var myEstimate: WeaponMatch? = null
    private var enemyEstimate: WeaponMatch? = null
    private var unassigned:String?=null
    private var seed: Pair<Int, Int>? = null
    private var seedCount = 0
    private var weaponRoles: Pair<Int?, Int?>? = null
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
        if(LiveArenaState.status.value.running && intent?.getBooleanExtra("autoControl",false)==true && TouchBridge.instance!=null) LiveArenaState.setAutoTouch(true)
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
        val (screenW,screenH)=controlDisplaySize()
        // A square buffer holds the mirrored display in either orientation. Resizing the virtual
        // display after the game turns sideways left the picture in the old upright layout, and
        // Android 14+ does not let a granted projection create a second display.
        val side=mirrorSide(screenW,screenH)

        val thread = HandlerThread("sds-live-vision").apply { start() }
        val handler = Handler(thread.looper)
        workerThread = thread
        workerHandler = handler

        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if(projection===proj){stopCapture();stopSelf()}
            }
        }, handler)

        val reader = captureReader(side, handler)
        imageReader = reader
        virtualDisplay = proj.createVirtualDisplay("sds-live-display", side, side, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler)
        LiveArenaState.update { it.copy(running = true, statusNote = "경기 시작 전 색깔 확인 중") }
    }

    private fun captureReader(side: Int, handler: Handler): ImageReader {
        val reader = ImageReader.newInstance(side, side, PixelFormat.RGBA_8888, 2)
        val square=Bitmap.createBitmap(side,side,Bitmap.Config.ARGB_8888)
        val packed=ByteBuffer.allocateDirect(side*side*4)
        val all=IntArray(side*side)
        var content:Bitmap?=null
        var stale=0
        reader.setOnImageAvailableListener({ r ->
            if (r !== imageReader) return@setOnImageAvailableListener
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.elapsedRealtime()
                if (now - lastAnalyzedAt < 90L) return@setOnImageAvailableListener
                lastAnalyzedAt = now

                val plane = img.planes[0]
                val bytes=packRgba(plane.buffer,side,side,plane.rowStride,plane.pixelStride,packed)
                    ?: return@setOnImageAvailableListener
                square.copyPixelsFromBuffer(bytes)
                square.getPixels(all,0,side,0,0,side,side)
                val (dw,dh)=controlDisplaySize()
                val box=mirroredContent(all,side,dw,dh)
                if(box==null){
                    // The display just turned and the mirror is still in the previous layout.
                    if(++stale==2){
                        if(LiveArenaState.status.value.autoTouchEnabled)TouchBridge.instance?.stopStickmanInput()
                        detector.clear();jumpHold.reset()
                        LiveArenaState.update {it.copy(myPos=null,enemyPos=null,decision=null,padStatus="화면 방향이 바뀌어 공유 화면을 맞추는 중",statusNote="화면 회전 맞추는 중 · 입력 대기")}
                    }
                    return@setOnImageAvailableListener
                }
                stale=0
                val (x,y,w,h)=box
                val old=content
                val frame=if(old!=null && old.width==w && old.height==h) old else {
                    old?.recycle();Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).also {content=it}
                }
                frame.setPixels(all,y*side+x,side,0,0,w,h)
                processLiveFrame(frame, now)
            } finally {
                img.close()
            }
        }, handler)

        return reader
    }

    private fun processLiveFrame(bitmap: Bitmap, now: Long) {
        val w=bitmap.width;val h=bitmap.height
        if(hudPixels.size!=w*h)hudPixels=IntArray(w*h)
        bitmap.getPixels(hudPixels,0,w,0,0,w,h)
        val right=padSettings.right
        val pad=detector.detect(hudPixels,w,h,right,now)
        frameProbe?.invoke(bitmap)
        if(pad==null && LiveArenaState.status.value.autoTouchEnabled){
            jumpHold.reset();TouchBridge.instance?.stopStickmanInput()
            LiveArenaState.update { it.copy(myPos=null,enemyPos=null,decision=null,myDetectedWeapon=null,enemyDetectedWeapon=null,
                observedEquipment=null, padStatus="선택한 쪽에서 원형 조이스틱을 찾는 중",statusNote="조이스틱 탐색 중 · 입력 대기") };return
        }
        val cands = findStickmanCandidates(bitmap).filter { c -> pad==null || hypot((c.point.x-pad.x)*w,(c.point.y-pad.y)*h)>pad.r*minOf(w,h)*1.15f }.take(12)
        var state = LiveArenaState.status.value
        val weapons = WeaponRepository.load(this)

        var myColor = state.myLockedColor
        var enemyColor = state.enemyLockedColor
        val topPair = if(myColor==null || enemyColor==null)combatPair(cands,hudPixels,w,h) else null

        // 1) Pre-match / initial color lock: read left & right stickman colors once and lock them!
        if (topPair != null && (myColor == null || enemyColor == null)) {
            val (a, b) = topPair
            val leftCand = if (a.point.x <= b.point.x) a else b
            val rightCand = if (a.point.x <= b.point.x) b else a
            val pair = leftCand.rgb to rightCand.rgb
            val old = seed
            seedCount = if (old != null && shadeDistance(old.first,pair.first)<.18f && shadeDistance(old.second,pair.second)<.18f) seedCount+1 else 1
            seed = pair
            if (seedCount >= 3 && shadeDistance(pair.first,pair.second)>=.18f) {
            myColor = if (state.startSideRight) rightCand.rgb else leftCand.rgb
            enemyColor = if (state.startSideRight) leftCand.rgb else rightCand.rgb
            LiveArenaState.update {
                it.copy(myLockedColor = myColor, enemyLockedColor = enemyColor)
            }
            state = LiveArenaState.status.value
            myWeaponVotes.reset()
            enemyWeaponVotes.reset()
            }
        }

        // 2) Throughout combat: identify player vs enemy by LOCKED BODY COLOR (independent of left/right!)
        val roles = myColor to enemyColor
        if (roles != weaponRoles) {
            myEstimate=null; enemyEstimate=null;unassigned=null; prevMe=null; prevEnemy=null
            myWeaponVotes.reset(); enemyWeaponVotes.reset(); lastWeaponAt=0; weaponRoles=roles
        }
        val me = if(myColor!=null && enemyColor!=null) colorTarget(cands,myColor,enemyColor,prevMe) else null
        val enemy = if(myColor!=null && enemyColor!=null) colorTarget(cands,enemyColor,myColor,prevEnemy) else null
        if (now-lastWeaponAt >= 250L) {
            lastWeaponAt=now
            val seen=WeaponRecognizer.inspect(this,hudPixels,w,h,me?.let { Actor(it.point,it.rgb) },enemy?.let {Actor(it.point,it.rgb)},pad)
            myEstimate=myWeaponVotes.update(seen.firstOrNull {it.grip==Grip.FIRST}?.match)
            enemyEstimate=enemyWeaponVotes.update(seen.firstOrNull {it.grip==Grip.SECOND}?.match)
            unassigned=seen.filter {it.grip==Grip.SHARED || it.grip==Grip.LOOSE}.take(3).joinToString(" · ") {
                it.match.weapon.nameKo+if(it.grip==Grip.SHARED) " (손이 겹침)" else " (손 밖)"
            }.ifEmpty {null}
        }
        val autoMyWeapon=myEstimate.takeIf { me!=null }; val autoEnemyWeapon=enemyEstimate.takeIf { enemy!=null }

        val myWeapon = weapons.find { it.id == state.myWeaponId } ?: autoMyWeapon?.weapon
        val enemyWeapon = weapons.find { it.id == state.enemyWeaponId } ?: autoEnemyWeapon?.weapon

        val dtSec = ((now - prevTime).coerceAtLeast(100L)) / 1000f
        val myVx = if (me != null && prevMe != null) (me.point.x - prevMe!!.point.x) / dtSec else 0f
        val myVy = if (me != null && prevMe != null) (me.point.y - prevMe!!.point.y) / dtSec else 0f
        val enVx = if (enemy != null && prevEnemy != null) (enemy.point.x - prevEnemy!!.point.x) / dtSec else 0f
        val enVy = if (enemy != null && prevEnemy != null) (enemy.point.y - prevEnemy!!.point.y) / dtSec else 0f

        prevMe = me
        prevEnemy = enemy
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
                myWeaponTop3 = null,
                enemyDetectedWeapon = autoEnemyWeapon?.weapon?.nameKo,
                enemyWeaponClass = autoEnemyWeapon?.shapeClass,
                enemyWeaponTop3 = null,
                observedEquipment=unassigned,
                decision = decision,
                padStatus=if(pad==null) "조이스틱 탐색 중" else "${if(right) "오른쪽" else "왼쪽"} 원 확인 · ${if(detector.knobMoved) "화면에서 손잡이 이동 관측" else "손잡이 이동은 아직 미확인"}",
                latencyMs = latency,
                statusNote = when {
                    pad==null && it.autoTouchEnabled -> "${if(right) "오른쪽" else "왼쪽"} 조이스틱 탐색 중 · 입력 대기"
                    me != null && enemy != null && myColor != null -> "색깔 잠금 추적 중 (${latency}ms)"
                    me != null || enemy != null -> "1명만 화면에 보임 · 색깔로 구분 중 (${latency}ms)"
                    else -> "스틱맨 탐색 중 (${latency}ms)"
                }
            )
        }

        if (LiveArenaState.status.value.autoTouchEnabled && pad != null) {
            val uncertain=me==null || enemy==null
            val charging=jumpHold.update(now,uncertain || decision.shouldJump,me?.point?.y)
            val cooldown = ((myWeapon?.estimatedChargeSec ?: 1.2f)*1000).toLong().coerceIn(450L,15000L)
            val release = !charging && !uncertain && decision.shouldReleaseSkill && now-lastSkillAt >= cooldown
            if(release) lastSkillAt=now
            val aimX=if(enemy!=null && me!=null) (enemy.point.x-me.point.x+enVx.coerceIn(-1f,1f)*.08f)*w/h else 0f
            val aimY=if(enemy!=null && me!=null) enemy.point.y-me.point.y+enVy.coerceIn(-1f,1f)*.08f else 0f
            val aimLength=hypot(aimX,aimY).coerceAtLeast(.01f)
            TouchBridge.instance?.updateStickmanTarget(
                pad=pad, aspect=w.toFloat()/h, sideRight=right,
                motion=if(charging) "위로 밀어 점프 충전" else if(release) "조준 후 가운데 탭" else if(decision.shouldStrike) "상대 쪽으로 밀어 공격" else "방향 밀기",
                joyX = if(charging) decision.joyX*.45f else if(release || decision.shouldStrike) aimX/aimLength else decision.joyX,
                joyY = if(charging) -1f else if(release || decision.shouldStrike) aimY/aimLength else decision.joyY,
                releaseSkillNow = release
            )
        } else {
            jumpHold.reset()
            TouchBridge.instance?.stopStickmanInput()
        }
    }

    private fun rgbDist(a: Int, b: Int): Int {
        val dr = abs(((a shr 16) and 255) - ((b shr 16) and 255))
        val dg = abs(((a shr 8) and 255) - ((b shr 8) and 255))
        val db = abs((a and 255) - (b and 255))
        return dr + dg + db
    }

    private fun stopCapture() {
        detector.clear();jumpHold.reset()
        TouchBridge.instance?.stopStickmanInput()
        seed=null; seedCount=0; weaponRoles=null; lastSkillAt=0;unassigned=null;myEstimate=null;enemyEstimate=null
        LiveArenaState.update { LiveStatus(startSideRight=it.startSideRight,myWeaponId=it.myWeaponId,enemyWeaponId=it.enemyWeaponId,statusNote="중지됨") }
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
