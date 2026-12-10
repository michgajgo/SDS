package com.supremeduelist.ai

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class CaptureInputTest {
    @Test fun lastRowWithoutPaddingDoesNotLoseOrShiftTheJoystickPixels(){
        val w=3;val h=3;val row=16;val out=ByteBuffer.allocateDirect(36)
        val raw=ByteBuffer.allocate(3+2*row+w*4);raw.position(3)
        for(y in 0 until h)for(x in 0 until w*4)raw.put(3+y*row+x,(19*y+x).toByte())
        val packed=packRgba(raw,w,h,row,4,out)!!
        for(y in 0 until h)for(x in 0 until w*4)assertEquals((19*y+x).toByte(),packed.get())
        assertEquals(3,raw.position());raw.limit(raw.limit()-1);assertNull(packRgba(raw,w,h,row,4,out))
    }
    @Test fun enemySlightlyAboveInReachDoesNotStarveAttacks(){
        val decision=AiDecisionEngine.decide(CombatSnapshot(CharacterPoint(.43f,.53f),CharacterPoint(.56f,.44f)))
        assertTrue(decision.shouldStrike && decision.shouldReleaseSkill && !decision.shouldJump)
    }
    @Test fun visibleHandsRequireRepeatedConsistentEvidence(){
        fun hit(id:Int)=WeaponMatch(WeaponEntry(id,"item","장비","A","근접","약 2초","","",RangeBand.MELEE,2f),.89f)
        val v=WeaponVoteTracker();assertNull(v.update(hit(1)));assertNull(v.update(hit(23)))
        assertEquals(23,v.update(hit(23))!!.weapon.id);assertNotNull(v.update(null));assertNull(v.update(null))
    }
    @Test fun sidewaysGameInsideTheSquareMirrorIsFoundAndAStaleUprightLayoutIsRejected(){
        val side=mirrorSide(2340,1080);assertTrue(side in 400..448)
        fun mirror(w:Int,h:Int):IntArray{val p=IntArray(side*side);val x0=(side-w)/2;val y0=(side-h)/2
            for(y in y0 until y0+h)for(x in x0 until x0+w)p[y*side+x]=0xff6aaff5.toInt();return p}
        val scale=minOf(side/2340f,side/1080f);val w=Math.round(2340*scale);val h=Math.round(1080*scale)
        val box=mirroredContent(mirror(w,h),side,2340,1080)!!
        assertEquals(listOf((side-w)/2,(side-h)/2,w,h),box.toList());assertTrue(box[2]>box[3])
        assertNull(mirroredContent(mirror(h,w),side,2340,1080))
        assertEquals(listOf((side-h)/2,(side-w)/2,h,w),mirroredContent(mirror(h,w),side,1080,2340)!!.toList())
    }
}
