package com.supremeduelist.ai

import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.view.Display

// A full-display MediaProjection and accessibility gestures must use the same coordinate space,
// even when the launcher is a small portrait activity under the landscape game.
@Suppress("DEPRECATION")
internal fun Context.controlDisplaySize():Pair<Int,Int> {
    val pt=Point()
    getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(pt)
    if(pt.x>0 && pt.y>0)return pt.x to pt.y
    val dm=resources.displayMetrics;return dm.widthPixels to dm.heightPixels
}
