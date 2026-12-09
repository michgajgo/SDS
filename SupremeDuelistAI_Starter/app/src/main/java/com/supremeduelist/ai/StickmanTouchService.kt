package com.supremeduelist.ai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Point
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.hypot
import kotlin.math.min

object TouchBridge {
    val notice = MutableStateFlow("선택한 쪽에서 조이스틱 원을 찾으면 자동으로 눌러요.")
    private val _connected = MutableStateFlow(false)
    val connected = _connected.asStateFlow()

    @Volatile
    var instance: StickmanTouchService? = null
        internal set

    internal fun setConnected(value: Boolean) {
        _connected.value = value
    }
}

/**
 * Continuous-hold virtual thumb controller for Supreme Duelist Stickman.
 *
 * Unlike short tap-and-release swipes (which reset the joystick and drop frames),
 * this service holds the finger down using StrokeDescription(..., willContinue = true)
 * and chains continueStroke() segments on Android's GestureResultCallback.onCompleted
 * so movement, upward jumping, and weapon aiming stay smooth and responsive.
 */
class StickmanTouchService : AccessibilityService() {
    private val pads by lazy { PadStore(this) }
    private val picker by lazy { PadPicker(this,::currentScreenSize) { pad,w,h ->
        pads.save(pad,w,h)
        TouchBridge.notice.value="중심 X ${(pad.x*100).toInt()}% · Y ${(pad.y*100).toInt()}% 저장. 시험 입력 중…"
        mainHandler.postDelayed({ if(currentScreenSize()==(w to h) && !LiveArenaState.status.value.autoTouchEnabled) runCalibrationTest(pad) },180L)
    } }
    fun startPicker(){
        LiveArenaState.setAutoTouch(false)
        TouchBridge.notice.value="3.5초 후 보정 화면이 열려요. 게임을 보여 주세요."
        picker.start(pads.right)
    }
    fun cancelPicker(){picker.close()}
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var active = false
    @Volatile private var targetJoyX = 0f
    @Volatile private var targetJoyY = 0f
    @Volatile private var pendingReleaseSkill = false
    private var releaseX=0f
    private var releaseY=0f
    private var targetTime=0L
    private var targetPad:Pad?=null
    private var targetAspect=1f
    private var actionLabel="방향 밀기"

    private var activeStroke: GestureDescription.StrokeDescription? = null
    private var curFingerX = 0f
    private var curFingerY = 0f
    private var gestureInFlight = false
    private var holdStartTimeMs = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        TouchBridge.instance = this
        TouchBridge.setConnected(true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Gesture-only service for personal practice mode.
    }

    override fun onInterrupt() {
        picker.close()
        stopStickmanInput()
        LiveArenaState.setAutoTouch(false)
    }

    override fun onDestroy() {
        picker.close(); mainHandler.removeCallbacksAndMessages(null)
        stopStickmanInput()
        LiveArenaState.setAutoTouch(false)
        TouchBridge.instance = null
        TouchBridge.setConnected(false)
        super.onDestroy()
    }

    /**
     * Reads the REAL current display size (correctly reflecting LANDSCAPE when the game is open).
     */
    private fun currentScreenSize(): Pair<Int, Int> {
        val display = getSystemService(android.hardware.display.DisplayManager::class.java)?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        val pt=Point()
        @Suppress("DEPRECATION")
        display?.getRealSize(pt)
        if(pt.x>0 && pt.y>0) return pt.x to pt.y
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    internal fun updateStickmanTarget(
        pad:Pad,aspect:Float,sideRight:Boolean,motion:String,
        joyX: Float,
        joyY: Float,
        releaseSkillNow: Boolean
    ) {
        if(Looper.myLooper()!=Looper.getMainLooper()) {
            mainHandler.post { updateStickmanTarget(pad,aspect,sideRight,motion,joyX,joyY,releaseSkillNow) }; return
        }
        if(!LiveArenaState.status.value.autoTouchEnabled || pads.right!=sideRight) return
        val previous=targetPad
        if(previous!=null && hypot(previous.x-pad.x,previous.y-pad.y)>.04f) { stopStickmanInput();targetPad=null;return }
        targetPad=pad;targetAspect=aspect;actionLabel=motion
        if(motion=="위로 밀어 점프 충전")pendingReleaseSkill=false
        targetTime=android.os.SystemClock.elapsedRealtime()
        targetJoyX = joyX.coerceIn(-1f, 1f)
        targetJoyY = joyY.coerceIn(-1f, 1f)
        if (releaseSkillNow) { pendingReleaseSkill = true; releaseX=joyX; releaseY=joyY }

        if (!active) {
            active = true
            mainHandler.post { pumpNextSegment() }
        } else if (!gestureInFlight) {
            mainHandler.post { pumpNextSegment() }
        }
    }

    fun stopStickmanInput() {
        if(Looper.myLooper()!=Looper.getMainLooper()) { mainHandler.post { stopStickmanInput() }; return }
        active = false
        targetPad=null
        pendingReleaseSkill = false
        if (!gestureInFlight) {
            val prev = activeStroke
            activeStroke = null
            if (prev != null && !gestureInFlight) {
                // Gracefully lift the finger at its current position
                val liftPath = Path().apply { moveTo(curFingerX, curFingerY) }
                val lift = prev.continueStroke(liftPath, 0L, 25L, false)
                runCatching {
                    dispatchGesture(GestureDescription.Builder().addStroke(lift).build(), null, null)
                }
            }
        }
    }

    /**
     * Runs a short 4-direction test (Up jump -> Left -> Right) on the calibrated joystick
     * so the user can visually confirm the virtual thumb hits the game's joystick.
     */
    private fun runCalibrationTest(pad:Pad) {
        mainHandler.post {
            val (w, h) = currentScreenSize()
            val (cx,cy,radius)=pad.pixels(w,h)
            val path = Path().apply {
                moveTo(cx, cy)
                lineTo(cx, (cy - radius).coerceAtLeast(20f)) // Jump UP
                lineTo((cx - radius).coerceAtLeast(20f), cy) // Move LEFT
                lineTo((cx + radius).coerceAtMost(w - 20f), cy) // Move RIGHT
                lineTo(cx, cy)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 650L, false)
            val ok=dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(),object:GestureResultCallback(){
                override fun onCompleted(g:GestureDescription?) { TouchBridge.notice.value="시험 입력 전달 완료 · 게임에서 조이스틱이 움직였는지 확인해 주세요." }
                override fun onCancelled(g:GestureDescription?) { TouchBridge.notice.value="시험 입력이 취소됐어요. 다른 터치를 멈추고 다시 보정해 주세요." }
            },mainHandler)
            if(!ok) TouchBridge.notice.value="시험 입력이 거부됐어요. 접근성 연결을 확인해 주세요."
        }
    }

    private fun pumpNextSegment() {
        if (!active || gestureInFlight) return
        if (!LiveArenaState.status.value.autoTouchEnabled || android.os.SystemClock.elapsedRealtime()-targetTime>1200L) { stopStickmanInput(); return }

        val (w, h) = currentScreenSize()
        val pad=targetPad ?: return
        if(kotlin.math.abs(w.toFloat()/h/targetAspect-1f)>.055f){
            TouchBridge.notice.value="화면 비율이 달라 입력 대기 중 · 전체 화면 공유로 시작해 주세요.";stopStickmanInput();return
        }

        val rawX = if(pendingReleaseSkill) releaseX else targetJoyX
        val rawY = if(pendingReleaseSkill) releaseY else targetJoyY

        val now = System.currentTimeMillis()
        // Android caps a single continuous gesture chain at 60 seconds; refresh cleanly every 12s or on skill release
        val plan=thumbSegment(pad,w,h,activeStroke?.let { curFingerX to curFingerY },rawX,rawY,pendingReleaseSkill || now-holdStartTimeMs>12_000L)
        val shouldLift=plan.lift
        if (shouldLift) pendingReleaseSkill = false

        val prev = activeStroke
        val segmentDurationMs = 64L

        val path=Path().apply { moveTo(plan.fromX,plan.fromY); if(plan.fromX!=plan.toX || plan.fromY!=plan.toY)lineTo(plan.toX,plan.toY) }
        curFingerX=plan.toX;curFingerY=plan.toY
        val stroke = if (prev == null) {
            holdStartTimeMs = now
            GestureDescription.StrokeDescription(path, 0L, segmentDurationMs, !shouldLift)
        } else {
            prev.continueStroke(path, 0L, segmentDurationMs, !shouldLift)
        }

        activeStroke = if (shouldLift) null else stroke
        gestureInFlight = true

        val ok = dispatchGesture(
            GestureDescription.Builder().addStroke(stroke).build(),
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if(active) TouchBridge.notice.value="중심 ${(pad.x*100).toInt()}%, ${(pad.y*100).toInt()}% · ${if(prev==null) "누름" else actionLabel} 입력 전달됨"
                    gestureInFlight = false
                    if (active) {
                        // Brief 45ms pause after lifting for a weapon skill release before pressing again
                        val delay = if (shouldLift) 45L else 0L
                        mainHandler.postDelayed({ pumpNextSegment() }, delay)
                    } else stopStickmanInput()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if(active) TouchBridge.notice.value="AI 입력 취소됨 · 친구의 터치 등 다른 입력과 겹치면 안드로이드가 취소할 수 있어요."
                    gestureInFlight = false
                    activeStroke = null
                    if (active) {
                        mainHandler.postDelayed({ pumpNextSegment() }, 80L)
                    }
                }
            },
            mainHandler
        )

        if (!ok) {
            TouchBridge.notice.value="AI 입력 전달 실패 · 접근성 연결을 확인해 주세요."
            gestureInFlight = false
            activeStroke = null
            if (active) {
                mainHandler.postDelayed({ pumpNextSegment() }, 120L)
            }
        }
    }
}
