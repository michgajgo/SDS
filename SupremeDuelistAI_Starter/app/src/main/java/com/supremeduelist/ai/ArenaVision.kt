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

/** Score the pair jointly: two fragments of one fighter, sky in the gap between limbs,
 * and a large patch of terrain must not become the two permanently locked colours. */
internal fun combatPair(candidates:List<StickmanCandidate>,pixels:IntArray,w:Int,h:Int):Pair<StickmanCandidate,StickmanCandidate>? {
    fun bucket(c:Int)=((c ushr 15) and 0x1c0) or ((c ushr 10) and 0x38) or ((c ushr 5) and 7)
    val histogram=IntArray(512);var n=0
    for(y in 1 until h step 5)for(x in 1 until w step 5){histogram[bucket(pixels[y*w+x])]++;n++}
    val scored=candidates.filter {it.quality>=3.1f && it.pixelCount>=18}.map {c->
        var bar=false; val cx=(c.point.x*w).toInt();val cy=(c.point.y*h).toInt();val s=min(w,h)
        for(y in max(0,cy-(s*.29f).toInt())..max(0,cy-(s*.04f).toInt()) step 2){
            var run=0
            for(x in max(0,cx-(s*.14f).toInt())..min(w-1,cx+(s*.14f).toInt())){val col=pixels[y*w+x];val r=(col ushr 16) and 255;val g=(col ushr 8) and 255;val b=col and 255
                run=if(b<70 && (r>190 && g<65 || g>190 && r<65))run+1 else 0
                if(run>=max(3,(s*.022f).roundToInt())){bar=true;break}}
            if(bar)break
        }
        c to (c.quality+(if(bar).9f else 0f)-(if(histogram[bucket(c.rgb)]>n*.030f)2.5f else 0f))
    }
    var best=Double.NEGATIVE_INFINITY;var pair:Pair<StickmanCandidate,StickmanCandidate>?=null
    for(i in scored.indices)for(j in i+1 until scored.size){val(a,sa)=scored[i];val(b,sb)=scored[j]
        if(shadeDistance(a.rgb,b.rgb)<.28f || hypot((a.point.x-b.point.x)*w,(a.point.y-b.point.y)*h)<min(w,h)*.044f)continue
        val value=(sa+sb+min(a.boxH,b.boxH).toFloat()/max(a.boxH,b.boxH)).toDouble()
        if(value>best){best=value;pair=a to b}
    };return pair
}
