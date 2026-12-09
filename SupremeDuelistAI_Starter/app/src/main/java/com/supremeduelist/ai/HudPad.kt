package com.supremeduelist.ai

import kotlin.math.*

/** The opaque blue/yellow thumb identifies a resting control. The translucent rim,
 * not the displaced thumb, anchors the continued touch during a drag. */
internal class HudPad {
    private var last:Pad?=null
    private var yellow=false
    private var lastKey=""
    private var lastScan=0L
    private var visited=ByteArray(0)
    private var queue=IntArray(0)
    fun clear(){ last=null;lastScan=0L }
    fun detect(p:IntArray,w:Int,h:Int,right:Boolean):Pad? {
        val key="$w:$h:$right"
        if(key!=lastKey){clear();lastKey=key}
        fun kind(c:Int):Int {
            val r=c shr 16 and 255; val g=c shr 8 and 255; val b=c and 255
            return when {
                r<28 && g in 95..138 && b in 172..222 && b-g in 56..104 -> 1
                r in 174..218 && g in 174..218 && abs(r-g)<18 && b<28 -> 2
                else -> 0
            }
        }
        fun ring(x:Float,y:Float,r:Float,gold:Boolean):Int {
            if(r<4 || x-r*1.09<0 || x+r*1.09>=w-1 || y-r*1.09<0 || y+r*1.09>=h-1) return 0
            var support=0;var edges=0
            for(i in 0 until 16){
                fun at(k:Float)=p[(y+sinA[i]*k*r).roundToInt()*w+(x+cosA[i]*k*r).roundToInt()]
                val a=at(.84f);val b=at(1.085f)
                val red=a shr 16 and 255;val green=a shr 8 and 255;val blue=a and 255
                if(if(gold) min(red,green)>blue+38 else blue>red+46 && green>red+34) support++
                if(abs(red-(b shr 16 and 255))+abs(green-(b shr 8 and 255))+abs(blue-(b and 255))>53) edges++
            }
            return if(support>=12 && edges>=9) support+edges else 0
        }
        last?.let { val(x,y,r)=it.pixels(w,h); if(ring(x,y,r,yellow)>0) return it }
        last=null
        val t=System.currentTimeMillis()
        if(t-lastScan<350)return null
        lastScan=t
        if(visited.size!=w*h){visited=ByteArray(w*h);queue=IntArray(w*h)}else visited.fill(0)
        var score=0; var winner:Pad?=null
        val xa=if(right) w/2 else 0; val xb=if(right) w else w/2
        for(y in h/6 until h) for(x in xa until xb){
            val start=y*w+x
            if(visited[start].toInt()!=0)continue
            val k=kind(p[start]);if(k==0)continue
            var head=0;var n=1;queue[0]=start;visited[start]=1
            var x0=x;var x1=x;var y0=y;var y1=y;var sx=0L;var sy=0L
            while(head<n){
                val j=queue[head++];val xx=j%w;val yy=j/w
                sx+=xx;sy+=yy;x0=min(x0,xx);x1=max(x1,xx);y0=min(y0,yy);y1=max(y1,yy)
                fun add(t:Int){if(visited[t].toInt()==0 && kind(p[t])==k){visited[t]=1;queue[n++]=t}}
                if(xx>xa)add(j-1);if(xx+1<xb)add(j+1);if(yy>h/6)add(j-w);if(yy+1<h)add(j+w)
            }
            val bw=x1-x0+1; val bh=y1-y0+1
            if(n<16 || bw.toFloat()/bh !in .77f..1.30f || n.toFloat()/(bw*bh) !in .59f.. .95f)continue
            val cx=sx.toFloat()/n;val cy=sy.toFloat()/n
            for(f in listOf(2.40f,2.55f,2.70f,2.85f)){
                val r=sqrt(n/Math.PI).toFloat()*f
                if(r/min(w,h) !in .033f.. .23f) continue
                val s=ring(cx,cy,r,k==2);if(s>score){score=s;winner=Pad(cx/w,cy/h,r/min(w,h));yellow=k==2}
            }
        }
        last=winner;return winner
    }
    companion object {
        private val cosA=FloatArray(16){cos(it*Math.PI/8).toFloat()}
        private val sinA=FloatArray(16){sin(it*Math.PI/8).toFloat()}
    }
}

/** Latch UP across frame-to-frame decision changes. The game charges while UP is
 * held; skill release must not lift the finger halfway through that charge. */
internal class JumpHold {
    private var began=-1L;private var next=0L;private var startY:Float?=null;private var rising=0
    fun reset(){began=-1L;next=0L;rising=0}
    fun update(now:Long,wanted:Boolean,y:Float?):Boolean {
        if(began<0 && wanted && now>=next){began=now;startY=y;rising=0}
        if(began<0)return false
        rising=if(y!=null && startY?.let { y<it-.045f }==true) rising+1 else 0
        if((now-began>=260 && rising>=2) || now-began>=1500){began=-1L;next=now+350;return false}
        return true
    }
}

internal data class ThumbSegment(val fromX:Float,val fromY:Float,val toX:Float,val toY:Float,val lift:Boolean)
internal fun thumbSegment(pad:Pad,w:Int,h:Int,previous:Pair<Float,Float>?,x:Float,y:Float,release:Boolean):ThumbSegment {
    val (cx,cy,r)=pad.pixels(w,h)
    if(previous==null)return ThumbSegment(cx,cy,cx,cy,false) // one DOWN at the measured centre first
    val norm=max(1f,hypot(x,y))
    return ThumbSegment(previous.first,previous.second,(cx+r*x/norm).coerceIn(1f,w-1f),(cy+r*y/norm).coerceIn(1f,h-1f),release)
}
