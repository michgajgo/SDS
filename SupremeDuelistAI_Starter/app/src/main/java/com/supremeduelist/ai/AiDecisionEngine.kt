package com.supremeduelist.ai

import android.content.Context
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot

enum class RangeBand(val label: String, val idealMinDist: Float, val idealMaxDist: Float) {
    MELEE("근접", 0.05f, 0.16f),
    MID("중거리", 0.14f, 0.28f),
    RANGED("원거리", 0.24f, 0.45f)
}

data class WeaponEntry(
    val id: Int,
    val name: String,
    val nameKo: String,
    val rank: String,
    val type: String,
    val charge: String,
    val skills: String,
    val notes: String,
    val rangeBand: RangeBand,
    val estimatedChargeSec: Float?
)

data class CombatSnapshot(
    val myPos: CharacterPoint?,
    val enemyPos: CharacterPoint?,
    val myVelocityX: Float = 0f,
    val myVelocityY: Float = 0f,
    val enemyVelocityX: Float = 0f,
    val enemyVelocityY: Float = 0f,
    val myHpRatio: Float? = null,
    val enemyHpRatio: Float? = null,
    val myWeapon: WeaponEntry? = null,
    val enemyWeapon: WeaponEntry? = null,
    val nowMs: Long = 0L
)

data class AiDecision(
    val moveLabel: String,
    val jumpLabel: String,
    val attackLabel: String,
    val reason: String,
    val joyX: Float,
    val joyY: Float,
    val shouldJump: Boolean = false,
    val shouldReleaseSkill: Boolean = false,
    val shouldStrike:Boolean=false
)

object WeaponRepository {
    @Volatile
    private var cached: List<WeaponEntry>? = null

    fun load(context: Context): List<WeaponEntry> {
        cached?.let { return it }
        val list = runCatching {
            val raw = context.assets.open("weapons_ko.json").bufferedReader().use { it.readText() }
            val arr = JSONObject(raw).getJSONArray("weapons")
            List(arr.length()) { idx ->
                val obj = arr.getJSONObject(idx)
                val type = obj.optString("type").ifBlank { "미확인" }
                val charge = obj.optString("charge").ifBlank { "미확인" }
                WeaponEntry(
                    id = obj.optInt("id"),
                    name = obj.optString("name").ifBlank { "Unknown" },
                    nameKo = obj.optString("nameKo").ifBlank { "미확인" },
                    rank = obj.optString("rank").ifBlank { "미확인" },
                    type = type,
                    charge = charge,
                    skills = obj.optString("skills").ifBlank { "미확인" },
                    notes = obj.optString("notes").ifBlank { "미확인" },
                    rangeBand = inferRangeBand(type),
                    estimatedChargeSec = parseSeconds(charge)
                )
            }
        }.getOrElse { emptyList() }
        cached = list
        return list
    }

    private fun inferRangeBand(type: String): RangeBand = when {
        "원거리" in type || "발사" in type || "투척" in type || "소환" in type -> {
            if ("근접" in type) RangeBand.MID else RangeBand.RANGED
        }
        "중거리" in type || "중근거리" in type || "회전" in type -> RangeBand.MID
        else -> RangeBand.MELEE
    }

    private fun parseSeconds(charge: String): Float? {
        val match = Regex("""(\d+(?:\.\d+)?)\s*초""").find(charge) ?: return null
        return match.groupValues[1].toFloatOrNull()
    }
}

object AiDecisionEngine {
    fun decide(s: CombatSnapshot): AiDecision {
        val me = s.myPos
        val enemy = s.enemyPos
        if (me == null || enemy == null) {
            return AiDecision(
                moveLabel = "위치 탐색 중",
                jumpLabel = "대기",
                attackLabel = "보류",
                reason = "내 캐릭터 또는 상대 위치가 확인되지 않아 중립 상태를 유지해요.",
                joyX = 0f,
                joyY = 0f
            )
        }

        val dx = enemy.x - me.x
        val dy = enemy.y - me.y
        val distance = hypot(dx, dy)
        val enemyOnRight = dx >= 0f
        val myBand = s.myWeapon?.rangeBand ?: RangeBand.MID
        val enemyBand = s.enemyWeapon?.rangeBand ?: RangeBand.MID

        // 1. Edge / fall recovery priority (strong upward jump toward center)
        val nearLeftEdge = me.x < 0.17f
        val nearRightEdge = me.x > 0.83f
        val fallingLow = me.y > 0.70f
        if (fallingLow || nearLeftEdge || nearRightEdge) {
            val recoveryX = when {
                nearLeftEdge -> 0.85f
                nearRightEdge -> -0.85f
                else -> if (me.x < 0.5f) 0.55f else -0.55f
            }
            val recoveryY = -1.0f
            return AiDecision(
                moveLabel = if (recoveryX > 0f) "중앙(우) 복귀" else "중앙(좌) 복귀",
                jumpLabel = if (fallingLow) "긴급 점프 복귀" else "가장자리 안전 점프",
                attackLabel = "생존 우선",
                reason = "화면 가장자리/하단 낙하 위험(x=${(me.x * 100).toInt()}%, y=${(me.y * 100).toInt()}%)이라 위로 점프하며 중앙으로 복귀해요.",
                joyX = recoveryX,
                joyY = recoveryY,
                shouldJump = true,
                shouldReleaseSkill = false
            )
        }

        // 2. Range management based on my weapon vs opponent weapon
        val desiredMin = if (enemyBand == RangeBand.MELEE && myBand != RangeBand.MELEE) {
            maxOf(myBand.idealMinDist, 0.20f)
        } else {
            myBand.idealMinDist
        }
        val desiredMax = myBand.idealMaxDist

        val closing = -(s.enemyVelocityX-s.myVelocityX).coerceIn(-1.8f,1.8f) * (if(enemyOnRight) 1f else -1f)
        if (closing > .22f && abs(dx)-closing*.20f < desiredMin && abs(dy)<.15f) {
            return AiDecision("접근 경로에서 이탈", "회피 도약", "회피 우선",
                "두 캐릭터의 상대 속도로 근접 충돌을 예상해 뒤로 물러나요.", if(enemyOnRight) -.92f else .92f, -.88f,true,false)
        }

        val (moveLabel, joyX) = when {
            distance > desiredMax -> (if (enemyOnRight) "오른쪽 접근" else "왼쪽 접근") to (if (enemyOnRight) 0.95f else -0.95f)
            distance < desiredMin -> (if (enemyOnRight) "왼쪽 거리 벌리기" else "오른쪽 거리 벌리기") to (if (enemyOnRight) -0.85f else 0.85f)
            else -> (if (enemyOnRight) "오른쪽 압박" else "왼쪽 압박") to (if (enemyOnRight) 0.55f else -0.55f)
        }

        // 3. Active vertical / jump judgment (Supreme Duelist uses joystick UP to jump)
        val enemyClosingFast = (enemyOnRight && s.enemyVelocityX < -0.14f) || (!enemyOnRight && s.enemyVelocityX > 0.14f)
        val stuckOnObstacle = distance > desiredMax && abs(s.myVelocityX) < 0.045f && abs(s.myVelocityY) < 0.06f && s.nowMs % 750L < 170L

        val (jumpLabel, joyY, shouldJump) = when {
            dy < -0.07f && (distance>desiredMax*1.25f || dy<-.16f) -> Triple("상승 추격 점프", -0.95f, true)
            enemyClosingFast && distance < 0.22f -> Triple("돌진 회피 점프", -0.95f, true)
            stuckOnObstacle -> Triple("장애물 넘기 점프", -1.0f, true)
            else -> Triple("지상 교전", -0.12f, false)
        }

        // 4. Attack / weapon skill release timing
        val inEffectiveRange = distance<=desiredMax*1.25f && (myBand!=RangeBand.RANGED || distance>=desiredMin*.50f)
        val shouldReleaseSkill = inEffectiveRange && abs(dy) < 0.20f && !shouldJump

        val attackLabel = when {
            shouldReleaseSkill -> "${s.myWeapon?.nameKo ?: "무기"} 스킬·공격 발동"
            inEffectiveRange && abs(dy) < 0.20f -> "${s.myWeapon?.nameKo ?: "무기"} 유효 사거리 타격"
            distance < desiredMin -> "근접 이탈 후 반격"
            else -> "거리 좁히며 접근"
        }

        val myName = s.myWeapon?.nameKo ?: "미지정"
        val enemyName = s.enemyWeapon?.nameKo ?: "미지정"
        val reason = "거리 ${(distance * 100).toInt()}% · 내($myName/${myBand.label}) vs 상대($enemyName/${enemyBand.label})."

        return AiDecision(
            moveLabel = moveLabel,
            jumpLabel = jumpLabel,
            attackLabel = attackLabel,
            reason = reason,
            joyX = joyX,
            joyY = joyY,
            shouldJump = shouldJump,
            shouldReleaseSkill = shouldReleaseSkill,
            shouldStrike = inEffectiveRange && !shouldJump
        )
    }
}
