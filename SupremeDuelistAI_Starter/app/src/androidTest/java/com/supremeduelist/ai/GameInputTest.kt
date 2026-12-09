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
        assertNotNull(pad); assertEquals(.875f,pad!!.x,.006f);assertEquals(.73f,pad.y,.009f)
        val players=findStickmanCandidates(frame).filter {hypot((it.point.x-pad.x)*w,(it.point.y-pad.y)*h)>pad.r*min(w,h)*1.15f}.take(12)
        val pair=checkNotNull(combatPair(players,pixels,w,h));val colors=listOf(pair.first.rgb,pair.second.rgb)
        assertTrue("Wrong body colours $colors",colors.any {it shr 16 and 255 >95 && (it and 255)<40} && colors.any {(it and 255)>70 && (it shr 8 and 255)<30})
        val a=colorTarget(players,colors[0],colors[1],null)!!;val b=colorTarget(players,colors[1],colors[0],null)!!
        assertEquals(66,WeaponRecognizer.getAllShapeClasses(ctx).size)
        for(mirror in listOf(false,true)){
            val p=if(mirror)IntArray(pixels.size){i->pixels[i/w*w+w-1-i%w]} else pixels
            fun actor(c:StickmanCandidate)=Actor(c.point.copy(x=if(mirror)1-c.point.x else c.point.x),c.rgb)
            val seen=WeaponRecognizer.inspect(ctx,p,w,h,actor(a),actor(b),pad.copy(x=if(mirror)1-pad.x else pad.x))
            val ids=seen.map {it.match.weapon.id};val info=seen.joinToString {"${it.match.weapon.name}/${it.grip}@${it.center}"}
            if(!mirror)android.util.Log.i("SDSProof","right=${pad.x},${pad.y},${pad.r} :: $info")
            assertEquals("Photographed duel objects: $info",setOf(23,8),ids.toSet())
            val glove=seen.first {it.match.weapon.id==23};val flying=seen.first {it.match.weapon.id==8}
            assertEquals(if(mirror).54f else .46f,glove.center.x,.018f);assertEquals(Grip.SHARED,glove.grip)
            assertEquals(if(mirror).695f else .305f,flying.center.x,.018f);assertEquals(Grip.LOOSE,flying.grip)
        }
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
            ins.waitForIdleSync()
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
            android.util.Log.i("SDSProof","Receiver: ${downs.size} centre presses; drag and separate tap; ${e.size} MotionEvents")
        }finally{
            LiveArenaState.setAutoTouch(false);shell("settings delete secure enabled_accessibility_services")
            ins.runOnMainSync {activity.finish()}
        }
    }
}
