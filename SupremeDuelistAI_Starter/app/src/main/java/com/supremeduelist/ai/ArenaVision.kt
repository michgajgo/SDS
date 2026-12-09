package com.supremeduelist.ai

import kotlin.math.*

internal fun analysisSize(width: Int, height: Int): Pair<Int, Int> {
    val scale = minOf(1.0, 448.0 / maxOf(width, height), sqrt(88000.0 / (width.toDouble() * height)))
    return maxOf(1, (width * scale).roundToInt()) to maxOf(1, (height * scale).roundToInt())
}

// Compare channel proportions as well as brightness: shadows shouldn't exchange roles.
internal fun shadeDistance(a: Int, b: Int): Float {
    fun channel(v: Int, s: Int) = (v ushr s) and 255
    fun peak(v: Int) = maxOf(32, channel(v,16), channel(v,8), channel(v,0))
    val p = peak(a); val q = peak(b)
    fun delta(s: Int) = abs(channel(a,s)/p.toFloat() - channel(b,s)/q.toFloat())
    return maxOf(delta(16),delta(8),delta(0)) + 0.45f * abs(p-q)/255f
}

internal fun colorTarget(candidates: List<StickmanCandidate>, own: Int, other: Int, previous: StickmanCandidate?): StickmanCandidate? = candidates.filter {
    val d = shadeDistance(it.rgb, own)
    it.quality >= 2.65f && d < .43f && d + .055f < shadeDistance(it.rgb, other)
}.minByOrNull {
    shadeDistance(it.rgb, own) - .025f * it.quality + .12f * (previous?.point?.let { p -> hypot(it.point.x-p.x,it.point.y-p.y) } ?: 0f)
}
