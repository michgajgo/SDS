package com.supremeduelist.ai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.hypot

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
    private var tapNext=false
    private var endOldContact=false
    private var boundedDrags=false
    private var notBefore=0L
    private val pump=Runnable { pumpNextSegment() }
    private fun schedule(ms:Long=0){
        if(gestureInFlight || !active)return
        notBefore=maxOf(notBefore,SystemClock.uptimeMillis()+ms)
        mainHandler.removeCallbacks(pump);mainHandler.postAtTime(pump,notBefore)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        val canTouch=(serviceInfo?.capabilities ?: 0) and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES != 0
        TouchBridge.instance = if(canTouch)this else null
        TouchBridge.setConnected(canTouch)
        if(!canTouch){LiveArenaState.setAutoTouch(false);TouchBridge.notice.value="접근성은 연결됐지만 시스템이 터치 기능을 허용하지 않았어요."}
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
    private fun currentScreenSize()=controlDisplaySize()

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
        if(motion=="위로 밀어 점프 충전"){pendingReleaseSkill=false;tapNext=false}
        targetTime=SystemClock.elapsedRealtime()
        targetJoyX = joyX.coerceIn(-1f, 1f)
        targetJoyY = joyY.coerceIn(-1f, 1f)
        if (releaseSkillNow && !tapNext) { pendingReleaseSkill = true; releaseX=joyX; releaseY=joyY }
        active=true
        schedule()
    }

    fun stopStickmanInput() {
        if(Looper.myLooper()!=Looper.getMainLooper()) { mainHandler.post { stopStickmanInput() }; return }
        active = false
        targetPad=null
        pendingReleaseSkill = false
        tapNext=false;mainHandler.removeCallbacks(pump)
        endOldContact=true
        finishOldContact()
    }

    private fun finishOldContact(){
        if(gestureInFlight)return
        endOldContact=false
        val prev=activeStroke ?: return
        activeStroke=null
        val lift=prev.continueStroke(Path().apply {moveTo(curFingerX,curFingerY)},0L,32L,false)
        send(lift) { schedule(48) }
    }

    private fun send(stroke:GestureDescription.StrokeDescription,done:(Boolean)->Unit){
        gestureInFlight=true
        val gesture=GestureDescription.Builder().addStroke(stroke).build()
        var settled=false
        lateinit var timeout:Runnable
        fun end(ok:Boolean){if(settled)return;settled=true;mainHandler.removeCallbacks(timeout);gestureInFlight=false;done(ok)}
        timeout=Runnable {boundedDrags=true;end(false)}
        mainHandler.postDelayed(timeout,stroke.duration+480L)
        val accepted=dispatchGesture(gesture,object:GestureResultCallback(){
            override fun onCompleted(g:GestureDescription?)=end(true)
            override fun onCancelled(g:GestureDescription?)=end(false)
        },mainHandler)
        if(!accepted)end(false)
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
        if(tapNext){
            tapNext=false
            val (cx,cy)=pad.pixels(w,h)
            val stroke=GestureDescription.StrokeDescription(Path().apply {moveTo(cx,cy)},0,84,false)
            send(stroke){ok->
                TouchBridge.notice.value=if(ok) "궁 입력: 손잡이 가운데를 짧게 눌렀다 뗐어요." else "가운데 탭이 취소됐어요."
                if(endOldContact)finishOldContact();schedule(90)
            };return
        }
        if(boundedDrags){
            val (cx,cy)=pad.pixels(w,h)
            val path=thumbSegment(pad,w,h,cx to cy,rawX,rawY,false)
            val skill=pendingReleaseSkill;pendingReleaseSkill=false
            val stroke=GestureDescription.StrokeDescription(Path().apply {moveTo(cx,cy);lineTo(path.toX,path.toY)},0,
                if(actionLabel=="위로 밀어 점프 충전")650L else 260L,false)
            TouchBridge.notice.value="손잡이 중심에서 방향 드래그를 요청했어요."
            send(stroke){ok->
                if(active && ok && !endOldContact && skill)tapNext=true
                if(!ok)TouchBridge.notice.value="드래그 응답이 없어요."
                if(endOldContact)finishOldContact();schedule(if(ok)65 else 180)
            };return
        }
        val now = SystemClock.elapsedRealtime()
        val previous=activeStroke?.let {curFingerX to curFingerY}
        val center=pad.pixels(w,h)
        // DOWN starts exactly at the knob, with a real MOVE in the same first dispatch. A
        // stationary willContinue stroke can stall before the old pump ever sends its drag.
        val plan=if(previous==null)thumbSegment(pad,w,h,center.first to center.second,rawX*.54f,rawY*.54f,false)
            else thumbSegment(pad,w,h,previous,rawX,rawY,pendingReleaseSkill || now-holdStartTimeMs>12_000L)
        val shouldLift=plan.lift
        val forSkill=shouldLift && pendingReleaseSkill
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
        if(prev==null)TouchBridge.notice.value="손잡이 중심에서 첫 드래그를 요청했어요."
        send(stroke){ok->
            if(!ok){ activeStroke=null;tapNext=false;boundedDrags=true;TouchBridge.notice.value="연속 입력이 취소되어 한 번에 드래그해요." }
            else if(active && !endOldContact){
                if(forSkill)tapNext=true
                TouchBridge.notice.value="${if(prev==null) "손잡이 중심 누름" else actionLabel} · 시스템에 입력을 보냈어요."
            }
            if(endOldContact)finishOldContact()
            schedule(if(!ok)120 else if(shouldLift)70 else 0)
        }
    }
}
