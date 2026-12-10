package com.supremeduelist.ai

import org.junit.Assert.*
import org.junit.Test

class PadTest {
    @Test fun splitPaneTouchesTheGameRatherThanTheLowerApp(){
        val pad=Pad.measured(1260f,1736f,1350f,1736f,1440,3120)!!
        val (x,y,r)=pad.pixels(720,1560)
        assertEquals(630f,x,.5f); assertEquals(868f,y,.5f); assertEquals(45f,r,.5f)
        assertTrue(3120*.76-1736>600)
    }
    @Test fun twoPadsScaleIndependently(){
        for(x in listOf(390f,2730f)) {
            val p=Pad.measured(x,1050f,x+190,1050f,3120,1440)!!
            val (cx,cy,r)=p.pixels(1560,720)
            assertEquals(x/2,cx,.1f); assertEquals(525f,cy,.1f); assertEquals(95f,r,.1f)
        }
        assertNull(Pad.measured(390f,1050f,2730f,1050f,3120,1440))
    }
}
