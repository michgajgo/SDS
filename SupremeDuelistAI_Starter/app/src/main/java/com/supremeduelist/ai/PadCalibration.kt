package com.supremeduelist.ai

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.*
import android.widget.*
import kotlin.math.*

internal data class Pad(val x:Float,val y:Float,val r:Float) {
    fun pixels(w:Int,h:Int) = Triple(x*w,y*h,r*min(w,h))
    companion object {
        fun measured(x:Float,y:Float,edgeX:Float,edgeY:Float,w:Int,h:Int):Pad? {
            if(w<=0 || h<=0 || x !in 0f..w.toFloat() || y !in 0f..h.toFloat()) return null
            val radius=hypot(edgeX-x,edgeY-y)/min(w,h)
            return if(radius in .012f.. .28f) Pad(x/w,y/h,radius) else null
        }
    }
}
internal class PadStore(context:Context) {
    private val prefs=context.getSharedPreferences("game_pad_v2",Context.MODE_PRIVATE)
    var right:Boolean
        get()=prefs.getBoolean("right",true)
        set(value){ prefs.edit().putBoolean("right",value).apply() }
    private fun key(w:Int,h:Int)="${if(right) "R" else "L"}_${if(w>=h) "wide" else "tall"}"
    fun read(w:Int,h:Int):Pad {
        val k=key(w,h)
        return Pad(prefs.getFloat(k+"x",if(right) .875f else .125f),prefs.getFloat(k+"y",.73f),prefs.getFloat(k+"r",.13f))
    }
    fun save(p:Pad,w:Int,h:Int){ val k=key(w,h); prefs.edit().putFloat(k+"x",p.x).putFloat(k+"y",p.y).putFloat(k+"r",p.r).apply() }
}

// One temporary system accessibility overlay. Raw touch coordinates and injected gestures
// are in the same display space, even if the game is in only one pane.
internal class PadPicker(val service:AccessibilityService,val size:()->Pair<Int,Int>,val picked:(Pad,Int,Int)->Unit) {
    private val handler=Handler(Looper.getMainLooper())
    private val wm=service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var layer:FrameLayout?=null
    fun close(){ handler.removeCallbacksAndMessages(null); layer?.let { runCatching { wm.removeViewImmediate(it) } }; layer=null }
    fun start(right:Boolean){
        close()
        handler.postDelayed({ show(right) },3500L)
    }
    private fun show(right:Boolean){
        val root=FrameLayout(service); val title=TextView(service); val cancel=Button(service)
        val side=if(right) "오른쪽" else "왼쪽"
        val (w,h)=size(); var cx:Float?=null; var cy=0f
        title.text="$side 조이스틱의 중심을 누르세요"; title.setTextColor(Color.WHITE); title.setBackgroundColor(0xDD182333.toInt()); title.setPadding(18,12,18,12)
        cancel.text="취소"; cancel.setOnClickListener { close(); TouchBridge.notice.value="보정을 취소했어요." }
        val bar=LinearLayout(service); bar.addView(title); bar.addView(cancel)
        root.addView(bar,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        root.setBackgroundColor(0x14000000); root.setOnTouchListener { _,event ->
            if(event.actionMasked==MotionEvent.ACTION_UP){
                if(size() != (w to h)){ close(); TouchBridge.notice.value="화면 방향이 바뀌었어요. 다시 보정해 주세요." }
                else if(cx==null){cx=event.rawX; cy=event.rawY; title.text="같은 원의 바깥 테두리를 누르세요"}
                else {
                    val pad=Pad.measured(cx!!,cy,event.rawX,event.rawY,w,h)
                    if(pad==null) title.text="거리가 맞지 않아요. 같은 원의 테두리를 눌러 주세요"
                    else { close(); picked(pad,w,h) }
                }
            }; true
        }
        val params=WindowManager.LayoutParams(-1,-1,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT)
        runCatching { wm.addView(root,params) }.onSuccess { layer=root; handler.postDelayed({close();TouchBridge.notice.value="보정 시간이 지났어요. 다시 시작해 주세요."},45000L) }.onFailure { TouchBridge.notice.value="보정 화면을 열지 못했어요. 접근성 연결을 확인해 주세요." }
    }
}
