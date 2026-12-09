package com.supremeduelist.ai

import javax.imageio.ImageIO
import org.junit.Assert.*
import org.junit.Test

class AutoThumbTest {
    private fun stamp(name:String,p:IntArray,w:Int,x:Int,y:Int){
        val image=javaClass.getResourceAsStream("/pads/$name.png")!!.use { ImageIO.read(it) }
        image.getRGB(0,0,image.width,image.height,p,y*w+x,w)
    }
    @Test fun realSoloControlOnRightNotLeftAndAnchorStaysDuringHold(){
        val p=IntArray(436*201);stamp("solo",p,436,347,112)
        val detector=HudPad();assertNull(detector.detect(p,436,201,false))
        val pad=detector.detect(p,436,201,true)!!;assertEquals(.875f,pad.x,.007f);assertEquals(.73f,pad.y,.009f)
        for(y in 134..157)for(x in 369..392)p[y*436+x]=0x393939
        assertEquals(pad,detector.detect(p,436,201,true));p.fill(0);assertNull(detector.detect(p,436,201,true))
    }
    @Test fun realDuelChoiceAndSplitPane(){
        val p=IntArray(436*201);stamp("left",p,436,20,112);stamp("right",p,436,347,112)
        val d=HudPad();assertEquals(.125f,d.detect(p,436,201,false)!!.x,.008f);assertEquals(.875f,d.detect(p,436,201,true)!!.x,.008f)
        val split=IntArray(201*436);stamp("split",split,201,158,225)
        assertEquals(.556f,d.detect(split,201,436,true)!!.y,.008f)
    }
    @Test fun detectedCenterActuallyFeedsDownThenUpwardHoldThenAimedLift(){
        val p=IntArray(436*201);stamp("solo",p,436,347,112);val pad=HudPad().detect(p,436,201,true)!!
        val down=thumbSegment(pad,3120,1440,null,.8f,-1f,true)
        assertEquals(2730f,down.fromX,22f);assertEquals(1050f,down.toY,18f);assertEquals(down.fromY,down.toY,0f);assertFalse(down.lift)
        val jump=JumpHold();var last=down
        for(t in 0..640 step 64){
            assertTrue(jump.update(t.toLong(),t==0,.55f))
            val held=thumbSegment(pad,3120,1440,last.toX to last.toY,.1f,-1f,false)
            assertFalse(held.lift);assertTrue(held.toY<down.toY-140);last=held
        }
        assertTrue(jump.update(710,false,.49f));assertFalse(jump.update(780,false,.48f))
        val attack=thumbSegment(pad,3120,1440,last.toX to last.toY,-1f,0f,true);assertTrue(attack.lift && attack.toX<down.toX-140)
    }
}
