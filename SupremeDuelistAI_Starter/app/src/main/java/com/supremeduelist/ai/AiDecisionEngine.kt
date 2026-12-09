package com.supremeduelist.ai

import android.content.Context
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot

enum class RangeBand(val label: String, val idealMinDist: Float, val idealMaxDist: Float) {
    MELEE("근접", 0.06f, 0.17f),
    MID("중거리", 0.15f, 0.30f),
    RANGED("원거리", 0.26f, 0.48f)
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
    val enemyWeapon: WeaponEntry? = null
)

data class AiDecision(
    val moveLabel: String,
    val jumpLabel: String,
    val attackLabel: String,
    val reason: String,
    val joyX: Float,
    val joyY: Float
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

        // 1. Edge / fall recovery priority
        val nearLeftEdge = me.x < 0.14f
        val nearRightEdge = me.x > 0.86f
        val fallingLow = me.y > 0.78f
        if (fallingLow || nearLeftEdge || nearRightEdge) {
            val recoveryX = when {
                nearLeftEdge -> 0.9f
                nearRightEdge -> -0.9f
                else -> if (me.x < 0.5f) 0.6f else -0.6f
            }
            val recoveryY = if (fallingLow) -0.9f else -0.35f
            return AiDecision(
                moveLabel = if (recoveryX > 0f) "중앙(우) 복귀" else "중앙(좌) 복귀",
                jumpLabel = if (fallingLow) "긴급 점프 복귀" else "안전 점프",
                attackLabel = "견제·생존 우선",
                reason = "화면 가장자리/하단 낙하 위험 구간(x=${(me.x * 100).toInt()}%, y=${(me.y * 100).toInt()}%)이라 중앙 복귀를 최우선으로 잡았어요.",
                joyX = recoveryX,
                joyY = recoveryY
            )
        }

        // 2. Range management based on my weapon vs opponent weapon
        val desiredMin = if (enemyBand == RangeBand.MELEE && myBand != RangeBand.MELEE) {
            maxOf(myBand.idealMinDist, 0.22f)
        } else {
            myBand.idealMinDist
        }
        val desiredMax = myBand.idealMaxDist

        val (moveLabel, joyX) = when {
            distance > desiredMax -> (if (enemyOnRight) "오른쪽 접근" else "왼쪽 접근") to (if (enemyOnRight) 0.85f else -0.85f)
            distance < desiredMin -> (if (enemyOnRight) "왼쪽 거리 벌리기" else "오른쪽 거리 벌리기") to (if (enemyOnRight) -0.8f else 0.8f)
            else -> "적정 사거리 유지" to (if (enemyOnRight) 0.25f else -0.25f)
        }

        // 3. Vertical / jump judgment
        val enemyClosingFast = (enemyOnRight && s.enemyVelocityX < -0.18f) || (!enemyOnRight && s.enemyVelocityX > 0.18f)
        val (jumpLabel, joyY) = when {
            dy < -0.12f -> "상승 추격 점프" to -0.8f
            enemyClosingFast && distance < 0.16f && enemyBand == RangeBand.MELEE -> "근접 돌진 회피 점프" to -0.75f
            else -> "지상 균형 유지" to 0f
        }

        // 4. Attack / skill timing
        val inEffectiveRange = distance in (desiredMin * 0.75f)..(desiredMax * 1.15f)
        val attackLabel = when {
            inEffectiveRange && abs(dy) < 0.16f -> {
                val weaponName = s.myWeapon?.nameKo ?: "무기"
                if (s.myWeapon?.estimatedChargeSec != null) "$weaponName 스킬·연계 각" else "$weaponName 유효 사거리 교전"
            }
            distance < desiredMin -> "근접 이탈 후 반격"
            else -> "거리 좁히며 충전 대기"
        }

        val myName = s.myWeapon?.nameKo ?: "미지정"
        val enemyName = s.enemyWeapon?.nameKo ?: "미지정"
        val reason = "거리 ${(distance * 100).toInt()}% · 내 무기($myName/${myBand.label}) vs 상대($enemyName/${enemyBand.label}). " +
            when {
                distance > desiredMax -> "유효 사거리 밖이라 거리를 좁혀요."
                distance < desiredMin -> "상대 근접 압박 구간이라 적정 거리로 빠져요."
                else -> "유효 사거리 안이라 자세를 유지하며 공격·스킬 타이밍을 노려요."
            }

        return AiDecision(
            moveLabel = moveLabel,
            jumpLabel = jumpLabel,
            attackLabel = attackLabel,
            reason = reason,
            joyX = joyX,
            joyY = joyY
        )
    }
}
