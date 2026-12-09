package com.supremeduelist.ai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.hypot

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

class StickmanTouchService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        TouchBridge.instance = this
        TouchBridge.setConnected(true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Gesture-only service for user-approved personal practice mode.
    }

    override fun onInterrupt() {
        LiveArenaState.setAutoTouch(false)
    }

    override fun onDestroy() {
        LiveArenaState.setAutoTouch(false)
        TouchBridge.instance = null
        TouchBridge.setConnected(false)
        super.onDestroy()
    }

    /**
     * Moves the virtual joystick from its calibrated center toward (joyX, joyY),
     * or executes a quick directional flick when attacking/using a weapon skill.
     */
    fun performStickmanInput(
        centerXNorm: Float,
        centerYNorm: Float,
        radiusPx: Float,
        joyX: Float,
        joyY: Float,
        attackDirectionX: Float?,
        attackDirectionY: Float?,
        durationMs: Long = 130L
    ): Boolean {
        val dm = resources.displayMetrics
        val startX = (centerXNorm * dm.widthPixels).coerceIn(20f, dm.widthPixels - 20f)
        val startY = (centerYNorm * dm.heightPixels).coerceIn(20f, dm.heightPixels - 20f)

        val dirX = attackDirectionX ?: joyX
        val dirY = attackDirectionY ?: joyY
        val mag = hypot(dirX, dirY).coerceAtLeast(0.01f)
        val normX = (dirX / mag).coerceIn(-1f, 1f)
        val normY = (dirY / mag).coerceIn(-1f, 1f)
        val scale = if (attackDirectionX != null) 1.15f else minOf(1f, mag)

        val endX = (startX + normX * radiusPx * scale).coerceIn(10f, dm.widthPixels - 10f)
        val endY = (startY + normY * radiusPx * scale).coerceIn(10f, dm.heightPixels - 10f)

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val effectiveDuration = if (attackDirectionX != null) 75L else durationMs.coerceIn(45L, 350L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, effectiveDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }
}
