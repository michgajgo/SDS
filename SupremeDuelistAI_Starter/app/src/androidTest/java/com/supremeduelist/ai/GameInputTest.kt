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
import android.media.projection.MediaProjectionManager
import android.media.projection.MediaProjectionConfig
import androidx.activity.result.contract.ActivityResultContracts
import android.view.accessibility.AccessibilityNodeInfo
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

    @Test fun scaledTurnedEquipmentStillBelongsToTheVisibleHand(){
        for(id in listOf(1,15,22,37)){
            val im=android.graphics.Bitmap.createBitmap(437,202,android.graphics.Bitmap.Config.ARGB_8888)
            val canvas=Canvas(im);canvas.drawColor(0xff6aaff5.toInt());val brush=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
            brush.color=0xffae0000.toInt();canvas.drawCircle(190f,100f,6f,brush);brush.strokeWidth=5f;canvas.drawLine(190f,102f,211f,102f,brush)
            val icon=WeaponRecognizer.loadIcon(ctx,id)!!;canvas.rotate(-29f,215f,100f);canvas.drawBitmap(icon,null,Rect(199,84,231,116),brush);icon.recycle()
            val list=WeaponRecognizer.inspect(ctx,im,Actor(CharacterPoint(190f/437,100f/202),0xae0000),null)
            assertTrue("rotated equipment $id: ${list.map {it.match.weapon.id to it.grip}}",list.any {it.match.weapon.id==id && it.grip==Grip.FIRST});im.recycle()
        }
    }

    @Test fun fullDisplaySharingToTouchReceiver(){
        val ui=ins.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fun shell(s:String){android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(s)).use {it.readBytes()} }
        // The user's order: open this app upright, share the screen, then play the game sideways.
        fun turn(rotation:Int,wide:Boolean){ui.setRotation(rotation);val until=SystemClock.elapsedRealtime()+5000
            while(ctx.controlDisplaySize().let{(it.first>it.second)!=wide} && SystemClock.elapsedRealtime()<until)SystemClock.sleep(80)}
        turn(UiAutomation.ROTATION_FREEZE_0,false)
        val activity=ins.startActivitySync(Intent(ctx,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        var game:android.app.Activity=activity
        val sizes=java.util.Collections.synchronizedSet(linkedSetOf<String>())
        val scene=scene();val events=java.util.Collections.synchronizedList(mutableListOf<E>())
        val origin=IntArray(2);val rect=Rect();var picked=false
        val frames=java.util.concurrent.atomic.AtomicInteger();val last=java.util.concurrent.atomic.AtomicReference<android.graphics.Bitmap?>()
        try {
            LiveCaptureService.frameProbe={im->sizes.add("${im.width}x${im.height}");if(frames.incrementAndGet()%6==1)last.set(im.copy(android.graphics.Bitmap.Config.ARGB_8888,false))}
            val arena={target:android.app.Activity->target.setContentView(object:View(target){
                val clock=android.graphics.Paint().apply {color=0xff468db1.toInt()}
                override fun onDraw(c:Canvas){val scale=min(width.toFloat()/scene.width,height.toFloat()/scene.height)
                    val dw=(scene.width*scale).roundToInt();val dh=(scene.height*scale).roundToInt();val x=(width-dw)/2;val y=(height-dh)/2
                    rect.set(x,y,x+dw,y+dh);getLocationOnScreen(origin);c.drawBitmap(scene,null,rect,null)
                    c.drawCircle(x+dw*.46f+(SystemClock.uptimeMillis()/80%30),y+dh*.08f,4f,clock);postInvalidateDelayed(70)}
                override fun onTouchEvent(e:MotionEvent):Boolean {events.add(E(e.actionMasked,e.rawX,e.rawY,e.eventTime));return true}
            })}
            shell("settings put secure enabled_accessibility_services ${ctx.packageName}/.StickmanTouchService");shell("settings put secure accessibility_enabled 1")
            val bind=SystemClock.elapsedRealtime()+8000
            while(TouchBridge.instance==null && SystemClock.elapsedRealtime()<bind)SystemClock.sleep(50)
            assertNotNull(TouchBridge.instance);PadStore(ctx).right=true
            ins.runOnMainSync {
                val launcher=activity.activityResultRegistry.register("game-frame-check",ActivityResultContracts.StartActivityForResult()){res->
                    if(res.resultCode==android.app.Activity.RESULT_OK && res.data!=null){
                        picked=true;ctx.startForegroundService(Intent(ctx,LiveCaptureService::class.java).apply {
                            putExtra(LiveCaptureService.EXTRA_CODE,res.resultCode);putExtra(LiveCaptureService.EXTRA_DATA,res.data);putExtra("autoControl",true)
                        })
                    }
                }
                val mgr=activity.getSystemService(MediaProjectionManager::class.java)!!
                launcher.launch(mgr.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()))
            }
            // Click the system's consent button on this test emulator, just as a user would.
            var clicked=false;val consent=SystemClock.elapsedRealtime()+10000
            while(!clicked && SystemClock.elapsedRealtime()<consent){
                val root=ui.rootInActiveWindow
                if(root?.packageName=="com.android.systemui")clicked=root.findAccessibilityNodeInfosByViewId("android:id/button1").any {it.isEnabled && it.performAction(AccessibilityNodeInfo.ACTION_CLICK)}
                if(!clicked)SystemClock.sleep(120)
            }
            assertTrue("Emulator screen-sharing prompt was not approved",clicked)
            val grant=SystemClock.elapsedRealtime()+6000
            while(!(picked && LiveArenaState.status.value.running) && SystemClock.elapsedRealtime()<grant)SystemClock.sleep(80)
            SystemClock.sleep(1200)
            val upright=sizes.toList()
            assertTrue("Sharing did not start upright: $upright",upright.any {it.split('x').let {d->d[0].toInt()<d[1].toInt()}})
            turn(UiAutomation.ROTATION_FREEZE_90,true);ins.waitForIdleSync()
            val found=SystemClock.elapsedRealtime()+5000
            while(SystemClock.elapsedRealtime()<found){
                var resumed:android.app.Activity?=null
                ins.runOnMainSync {resumed=androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).firstOrNull()}
                val r=resumed;if(r!=null && r.resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE){game=r;break}
                SystemClock.sleep(80)
            }
            ins.runOnMainSync {arena(game)};ins.waitForIdleSync()
            val end=SystemClock.elapsedRealtime()+15000
            var observed=false;var acted=false
            while(SystemClock.elapsedRealtime()<end && !(observed && acted)){
                val state=LiveArenaState.status.value
                observed=observed || state.myPos!=null && state.enemyPos!=null && listOf(state.myDetectedWeapon,state.enemyDetectedWeapon,state.observedEquipment).any {it?.contains("부메랑")==true}
                val cx=origin[0]+rect.left+rect.width()*.875f;val cy=origin[1]+rect.top+rect.height()*.73f
                val es=synchronized(events){events.toList()};val downs=es.filter {it.a==MotionEvent.ACTION_DOWN}
                acted=downs.any {hypot(it.x-cx,it.y-cy)<rect.height()*.045f} && es.any {it.a==MotionEvent.ACTION_MOVE && hypot(it.x-cx,it.y-cy)>rect.height()*.055f}
                SystemClock.sleep(90)
            }
            fun keep(bm:android.graphics.Bitmap?,name:String){if(bm!=null){
                val pipes=ui.executeShellCommandRw("dd of=/data/local/tmp/$name.png")
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use {bm.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
                android.os.ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use {it.readBytes()}
            }}
            keep(last.get(),"sds-arena-frame");keep(ui.takeScreenshot(),"sds-arena-display")
            val latest=last.get();assertTrue("Capture stayed upright after the game turned sideways: sizes=$sizes",latest!=null && latest.width>latest.height)
            assertTrue("No opt-in capture -> pad drag: picked=$picked frames=${frames.get()} view=$rect origin=${origin.toList()} focused=${ui.rootInActiveWindow?.packageName} events=${events.size} state=${LiveArenaState.status.value} input=${TouchBridge.notice.value} sizes=$sizes",acted)
            assertTrue("Missing photographed weapons on the live capture: ${LiveArenaState.status.value}",observed)
            android.util.Log.i("SDSProof","Upright launch -> sideways arena: capture $sizes, ${events.size} events on the displayed arena")
        }finally{
            LiveCaptureService.frameProbe=null;LiveArenaState.setAutoTouch(false);ctx.stopService(Intent(ctx,LiveCaptureService::class.java));shell("settings delete secure enabled_accessibility_services")
            ins.runOnMainSync {game.finish();if(game!==activity)activity.finish()};ins.waitForIdleSync();ui.setRotation(UiAutomation.ROTATION_UNFREEZE)
        }
    }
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
            assertTrue("Android did not load the gesture capability from the installed manifest",touch.serviceInfo.capabilities and android.accessibilityservice.AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES != 0)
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
