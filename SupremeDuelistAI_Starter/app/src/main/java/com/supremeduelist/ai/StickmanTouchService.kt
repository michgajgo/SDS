package com.supremeduelist.ai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    fun dragJoystick(
        centerXNorm: Float,
        centerYNorm: Float,
        radiusPx: Float,
        joyX: Float,
        joyY: Float,
        durationMs: Long = 130L
    ): Boolean {
        val dm = resources.displayMetrics
        val startX = (centerXNorm * dm.widthPixels).coerceIn(20f, dm.widthPixels - 20f)
        val startY = (centerYNorm * dm.heightPixels).coerceIn(20f, dm.heightPixels - 20f)
        val endX = (startX + joyX.coerceIn(-1f, 1f) * radiusPx).coerceIn(10f, dm.widthPixels - 10f)
        val endY = (startY + joyY.coerceIn(-1f, 1f) * radiusPx).coerceIn(10f, dm.heightPixels - 10f)

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(40L, 400L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }
}
