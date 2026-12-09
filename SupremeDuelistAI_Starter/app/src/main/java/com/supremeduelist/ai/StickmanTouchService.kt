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
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var active = false
    @Volatile private var targetCenterXNorm = 0.85f
    @Volatile private var targetCenterYNorm = 0.76f
    @Volatile private var targetJoyX = 0f
    @Volatile private var targetJoyY = 0f
    @Volatile private var pendingReleaseSkill = false
    private var releaseX=0f
    private var releaseY=0f
    private var targetTime=0L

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
        stopStickmanInput()
        LiveArenaState.setAutoTouch(false)
    }

    override fun onDestroy() {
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

    fun updateStickmanTarget(
        centerXNorm: Float,
        centerYNorm: Float,
        joyX: Float,
        joyY: Float,
        releaseSkillNow: Boolean
    ) {
        if(Looper.myLooper()!=Looper.getMainLooper()) {
            mainHandler.post { updateStickmanTarget(centerXNorm,centerYNorm,joyX,joyY,releaseSkillNow) }; return
        }
        if(!LiveArenaState.status.value.autoTouchEnabled) return
        targetTime=android.os.SystemClock.elapsedRealtime()
        targetCenterXNorm = centerXNorm.coerceIn(0.06f, 0.94f)
        targetCenterYNorm = centerYNorm.coerceIn(0.15f, 0.92f)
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
    fun runCalibrationTest(centerXNorm: Float, centerYNorm: Float) {
        mainHandler.post {
            val (w, h) = currentScreenSize()
            val cx = (centerXNorm * w).coerceIn(30f, w - 30f)
            val cy = (centerYNorm * h).coerceIn(30f, h - 30f)
            val radius = (min(w, h) * 0.16f).coerceIn(120f, 260f)
            val path = Path().apply {
                moveTo(cx, cy)
                lineTo(cx, (cy - radius).coerceAtLeast(20f)) // Jump UP
                lineTo((cx - radius).coerceAtLeast(20f), cy) // Move LEFT
                lineTo((cx + radius).coerceAtMost(w - 20f), cy) // Move RIGHT
                lineTo(cx, cy)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 650L, false)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        }
    }

    private fun pumpNextSegment() {
        if (!active || gestureInFlight) return
        if (!LiveArenaState.status.value.autoTouchEnabled || android.os.SystemClock.elapsedRealtime()-targetTime>350L) { stopStickmanInput(); return }

        val (w, h) = currentScreenSize()
        val centerX = (targetCenterXNorm * w).coerceIn(30f, w - 30f)
        val centerY = (targetCenterYNorm * h).coerceIn(30f, h - 30f)
        // Use 16% of the shorter screen dimension (~170-230px on Galaxy) so the joystick clears its deadzone cleanly
        val radius = min(w, h) * 0.165f

        val rawX = if(pendingReleaseSkill) releaseX else targetJoyX
        val rawY = if(pendingReleaseSkill) releaseY else targetJoyY
        val mag = hypot(rawX, rawY)
        val (nx, ny) = if (mag > 0.05f) {
            val clampedMag = min(1f, mag)
            (rawX / mag) * clampedMag to (rawY / mag) * clampedMag
        } else {
            0f to 0f
        }

        val dstX = (centerX + nx * radius).coerceIn(12f, w - 12f)
        val dstY = (centerY + ny * radius).coerceIn(12f, h - 12f)

        val now = System.currentTimeMillis()
        // Android caps a single continuous gesture chain at 60 seconds; refresh cleanly every 12s or on skill release
        val shouldLift = pendingReleaseSkill || (activeStroke != null && now - holdStartTimeMs > 12_000L)
        if (pendingReleaseSkill) pendingReleaseSkill = false

        val prev = activeStroke
        val segmentDurationMs = 64L

        val stroke = if (prev == null) {
            holdStartTimeMs = now
            val path = Path().apply {
                moveTo(centerX, centerY)
                lineTo(dstX, dstY)
            }
            curFingerX = dstX
            curFingerY = dstY
            GestureDescription.StrokeDescription(path, 0L, segmentDurationMs, !shouldLift)
        } else {
            val path = Path().apply {
                moveTo(curFingerX, curFingerY)
                lineTo(dstX, dstY)
            }
            curFingerX = dstX
            curFingerY = dstY
            prev.continueStroke(path, 0L, segmentDurationMs, !shouldLift)
        }

        activeStroke = if (shouldLift) null else stroke
        gestureInFlight = true

        val ok = dispatchGesture(
            GestureDescription.Builder().addStroke(stroke).build(),
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    gestureInFlight = false
                    if (active) {
                        // Brief 45ms pause after lifting for a weapon skill release before pressing again
                        val delay = if (shouldLift) 45L else 0L
                        mainHandler.postDelayed({ pumpNextSegment() }, delay)
                    } else stopStickmanInput()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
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
            gestureInFlight = false
            activeStroke = null
            if (active) {
                mainHandler.postDelayed({ pumpNextSegment() }, 120L)
            }
        }
    }
}
