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
}
