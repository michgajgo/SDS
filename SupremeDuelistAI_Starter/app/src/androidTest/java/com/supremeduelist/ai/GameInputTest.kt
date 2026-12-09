package com.supremeduelist.ai

import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Point
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.graphics.Canvas
import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.*

@RunWith(AndroidJUnit4::class)
class GameInputTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = ins.targetContext
    private fun scene() = ins.context.assets.open("duel.png").use { BitmapFactory.decodeStream(it) }

    @Test fun photographedDuel() {
        val frame=scene();val w=frame.width;val h=frame.height
        val pixels=IntArray(w*h);frame.getPixels(pixels,0,w,0,0,w,h)
        val pad=HudPad().detect(pixels,w,h,true)
        val players=findStickmanCandidates(frame).filter { it.point.x in .38f.. .61f && it.point.y in .37f.. .65f }
        val red=players.first { it.rgb shr 16 and 255 > 95 && (it.rgb and 255)<40 }
        val purple=players.first { (it.rgb and 255)>70 && (it.rgb shr 8 and 255)<30 }
        val left=WeaponRecognizer.identifyNearCharacter(ctx,frame,red.point,red.rgb,purple.point)
        val right=WeaponRecognizer.identifyNearCharacter(ctx,frame,purple.point,purple.rgb,red.point)
        println("resting pad=$pad; near actors=${left?.weapon?.name}/${right?.weapon?.name}")
        assertNotNull(pad); assertEquals(.875f,pad!!.x,.006f);assertEquals(.73f,pad.y,.009f)
        // Neither the clipping characters nor their life bars are weapons.
        assertTrue("False equipment at overlap: ${left?.weapon?.name} / ${right?.weapon?.name}",
            listOfNotNull(left,right).all { it.weapon.id==23 })
    }

    private data class E(val a:Int,val x:Float,val y:Float,val t:Long)
    @Suppress("DEPRECATION")
    @Test fun selectedPadReceivesDragAndSeparateTap() {
        // Instrumentation receiver only. No fixture Activity/permission is shipped in the APK.
        val ui=ins.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fun shell(s:String){android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(s)).use {it.readBytes()} }
        val service="${ctx.packageName}/.StickmanTouchService"
        val activity=ins.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val events=java.util.Collections.synchronizedList(mutableListOf<E>())
        try {
            val scene=scene()
            ins.runOnMainSync {
                activity.setContentView(object: View(activity) {
                    override fun onDraw(c:Canvas){super.onDraw(c);c.drawBitmap(scene,null,Rect(0,0,width,height),null)}
                }.apply {setOnTouchListener { _,e ->
                    events.add(E(e.actionMasked,e.rawX,e.rawY,e.eventTime));true
                }})
            }
            shell("settings put secure enabled_accessibility_services $service");shell("settings put secure accessibility_enabled 1")
            val bound=SystemClock.elapsedRealtime()+8000
            while(TouchBridge.instance==null && SystemClock.elapsedRealtime()<bound)SystemClock.sleep(50)
            val touch=checkNotNull(TouchBridge.instance){"test accessibility service did not bind"}
            val dm=ctx.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
            val size=Point().also {dm.getDisplay(0).getRealSize(it)}
            val frame=scene();val pixels=IntArray(frame.width*frame.height);frame.getPixels(pixels,0,frame.width,0,0,frame.width,frame.height)
            val pad=HudPad().detect(pixels,frame.width,frame.height,true)!!
            val (x,y,r)=pad.pixels(size.x,size.y);PadStore(ctx).right=true
            LiveArenaState.setAutoTouch(true)
            val start=SystemClock.elapsedRealtime()
            var fired=false
            while(SystemClock.elapsedRealtime()-start<2300){
                val fire=!fired && SystemClock.elapsedRealtime()-start>580
                touch.updateStickmanTarget(pad,size.x.toFloat()/size.y,true,"방향 밀기",.8f,-.2f,fire)
                if(fire)fired=true
                SystemClock.sleep(75)
            }
            val e=synchronized(events){events.toList()}
            val downs=e.withIndex().filter {it.value.a==MotionEvent.ACTION_DOWN}
            val focus=android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("dumpsys window")).bufferedReader().useLines { lines->lines.firstOrNull {"mCurrentFocus=" in it} }.orEmpty()
            assertTrue("No DOWN (count=${e.size}, screen=$size, $focus, ${TouchBridge.notice.value}, auto=${LiveArenaState.status.value.autoTouchEnabled})", downs.any {hypot(it.value.x-x,it.value.y-y)<6})
            assertTrue("No directional drag",e.any {it.a==MotionEvent.ACTION_MOVE && it.x>x+r*.55f})
            val tap=downs.any { (i,down) ->
                val contact=e.drop(i+1).takeWhile {it.a!=MotionEvent.ACTION_DOWN}
                val up=contact.firstOrNull {it.a==MotionEvent.ACTION_UP}
                up!=null && up.t-down.t in 30..230 && hypot(down.x-x,down.y-y)<6 && contact.all {hypot(it.x-x,it.y-y)<6}
            }
            assertTrue("Game surface received drag, but no independent centre DOWN/UP tap",tap)
        }finally{
            LiveArenaState.setAutoTouch(false);shell("settings delete secure enabled_accessibility_services")
            ins.runOnMainSync {activity.finish()}
        }
    }
}
