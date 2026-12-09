package com.supremeduelist.ai

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class ArenaBetaTest {
    @Test fun boundedFramesKeepAspectRatio() {
        for ((w,h) in listOf(320 to 160, 3120 to 1440, 720 to 1600, 2000 to 2000, 4096 to 900)) {
            val (x,y)=analysisSize(w,h)
            assertTrue(x<=448 && y<=448 && x*y<89000 && abs(x*h.toDouble()/w-y)<2)
        }
    }
    private fun actor(x:Float,color:Int)=StickmanCandidate(CharacterPoint(x,.5f),color,80,9,16,.4f,.8f,4f)
    @Test fun crossingInShadowPreservesRolesAndRejectsMissingActor() {
        val red=0xe02828; val blue=0x2828df
        val before=actor(.2f,red); val mine=actor(.8f,0x911a1a); val theirs=actor(.2f,blue)
        val all=listOf(theirs,actor(.22f,0x31e010),mine)
        assertSame(mine,colorTarget(all,red,blue,before))
        assertNull(colorTarget(all.dropLast(1),red,blue,before))
    }
    @Test fun closingThreatOverridesSkillAndEdgeRecoveryWins() {
        val snap=CombatSnapshot(CharacterPoint(.4f,.5f),CharacterPoint(.62f,.51f),enemyVelocityX=-.7f)
        val dodge=AiDecisionEngine.decide(snap)
        assertTrue(dodge.shouldJump && dodge.joyX<0 && !dodge.shouldReleaseSkill)
        val edge=AiDecisionEngine.decide(snap.copy(myPos=CharacterPoint(.11f,.51f)))
        assertTrue(edge.joyX>0 && edge.shouldJump)
        assertTrue(AiDecisionEngine.decide(snap.copy(enemyVelocityX=0f)).shouldReleaseSkill)
    }
}
