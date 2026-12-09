package com.supremeduelist.ai

import kotlin.math.*

private fun channel(c:Int,s:Int)=(c ushr s) and 255
private fun delta(a:Int,b:Int)=maxOf(abs(channel(a,16)-channel(b,16)),abs(channel(a,8)-channel(b,8)),abs(channel(a,0)-channel(b,0)))
private fun peak(c:Int)=maxOf(channel(c,16),channel(c,8),channel(c,0))
private fun key(c:Int)=((c ushr 12) and 0xf00) or ((c ushr 8) and 0xf0) or ((c ushr 4) and 15)

/** Four radial shells × sixteen sectors. Rotate/reflect both silhouette and material colours
 * together, rather than treating every blue object with the same area as the same item. */
internal class SpritePrint(val palette:FloatArray,val mass:FloatArray,val material:IntArray,val aspect:Float,val density:Float) {
    val shape get()=when {aspect>=4.2f->"장검·창형";aspect>=1.9f->"중형·원거리형";density>=.60f->"구체·방패형";else->"특수·곡선형"}
    fun coarse(t:SpritePrint):Float {
        var dot=0f;for(i in palette.indices)dot+=palette[i]*t.palette[i]
        return .42f*dot+.12f*min(aspect,t.aspect)/max(aspect,t.aspect)
    }
    fun align(t:SpritePrint):Float {
        var best=0f
        for(flip in 0..1)for(rot in 0..15){
            var score=0f
            for(i in 0..63){
                if(mass[i]==0f)continue
                val a=(i-rot) and 15;val j=(i and 48)+(if(flip==0)a else 15-a)
                score+=mass[i]*t.mass[j]*(.42f+.58f*max(0f,1-delta(material[i],t.material[j])/145f))
            }
            best=max(best,score)
        }
        return best
    }
    companion object {
        fun make(idx:IntArray,n:Int,p:IntArray,w:Int):SpritePrint? {
            if(n<10)return null
            var mx=0.0;var my=0.0;var x0=w;var x1=0;var y0=Int.MAX_VALUE;var y1=0
            for(k in 0 until n){val i=idx[k];val x=i%w;val y=i/w;mx+=x;my+=y;x0=min(x0,x);x1=max(x1,x);y0=min(y0,y);y1=max(y1,y)}
            mx/=n;my/=n
            var xx=0.0;var yy=0.0;var xy=0.0
            val bins=FloatArray(216)
            for(k in 0 until n){val i=idx[k];val x=i%w-mx;val y=i/w-my;xx+=x*x;yy+=y*y;xy+=x*y
                val c=p[i];bins[(channel(c,16)/43)*36+(channel(c,8)/43)*6+channel(c,0)/43]++}
            var hist=bins
            for(step in intArrayOf(1,6,36)){
                val next=hist.copyOf();for(i in hist.indices){val axis=(i/step)%6
                    if(axis>0)next[i]+=.38f*hist[i-step];if(axis<5)next[i]+=.38f*hist[i+step]};hist=next
            }
            val sum=hist.sum();for(i in hist.indices)hist[i]=sqrt(hist[i]/sum)
            val trace=(xx+yy)/n;val disc=sqrt((xx-yy)*(xx-yy)+4*xy*xy)/n
            val aspect=sqrt(max(.1,(trace+disc)/2)/max(.1,(trace-disc)/2)).toFloat();val scale=sqrt(trace).coerceAtLeast(.1)
            val m=FloatArray(64);val r=IntArray(64);val g=IntArray(64);val b=IntArray(64)
            for(k in 0 until n){val i=idx[k];val x=i%w-mx;val y=i/w-my;val c=p[i]
                val a=((atan2(y,x)*8/PI+16).toInt()) and 15;val j=min(3,(sqrt(x*x+y*y)*2/scale).toInt())*16+a
                m[j]++;r[j]+=channel(c,16);g[j]+=channel(c,8);b[j]+=channel(c,0)}
            val material=IntArray(64){i->val z=m[i].toInt().coerceAtLeast(1);((r[i]/z) shl 16) or ((g[i]/z) shl 8) or (b[i]/z)}
            for(i in m.indices)m[i]=sqrt(m[i]/n)
            return SpritePrint(hist,m,material,aspect,n.toFloat()/((x1-x0+1)*(y1-y0+1)))
        }
    }
}

internal data class Actor(val point:CharacterPoint,val color:Int?)
internal enum class Grip { FIRST,SECOND,SHARED,LOOSE }
internal data class Sight(val match:WeaponMatch,val center:CharacterPoint,val grip:Grip)
internal data class Sprite(val weapon:WeaponEntry,val print:SpritePrint)

internal class WeaponSight {
    private var mask=ByteArray(0);private var core=ByteArray(0);private var queue=IntArray(0)
    private val counts=IntArray(4096)
    fun inspect(p:IntArray,w:Int,h:Int,refs:List<Sprite>,a:Actor?,b:Actor?,pad:Pad?):List<Sight>{
        val actors=listOfNotNull(a,b);if(actors.isEmpty() || refs.isEmpty() || min(w,h)<16)return emptyList()
        val unit=min(w,h)*(pad?.let{min(1f,it.r/.13f)}?:1f)
        val x0=max(1,(actors.minOf {it.point.x}*w-unit*.54f).toInt());val x1=min(w-2,(actors.maxOf {it.point.x}*w+unit*.54f).toInt())
        val y0=max(1,(actors.minOf {it.point.y}*h-unit*.34f).toInt());val y1=min(h-2,(actors.maxOf {it.point.y}*h+unit*.34f).toInt())
        if(x1<=x0 || y1<=y0)return emptyList()
        if(mask.size!=w*h){mask=ByteArray(w*h);core=ByteArray(w*h);queue=IntArray(w*h)}else{mask.fill(0);core.fill(0)}
        counts.fill(0);var samples=0
        for(y in 0 until h step 3)for(x in 0 until w step 3){counts[key(p[y*w+x])]++;samples++}
        val most=counts.indices.filter {counts[it]>samples*.009f}.sortedByDescending {counts[it]}.take(16)
        val modes=most.map { k->val r=(k shr 8)*16+8;val g=((k shr 4) and 15)*16+8;val blue=(k and 15)*16+8
            (r shl 16) or (g shl 8) or blue }.toIntArray()
        val ac=a?.color;val bc=b?.color
        for(y in y0..y1)for(x in x0..x1){val i=y*w+x;val c=p[i]
            if(peak(c)<=39 || ac!=null && delta(c,ac)<=60 || bc!=null && delta(c,bc)<=60)continue
            if(modes.any {delta(c,it)<=32})continue
            mask[i]=1
        }
        // Discard the single-pixel antialiased lines that otherwise join a glove to a limb or an entire platform.
        for(y in y0..y1)for(x in x0..x1){val i=y*w+x;if(mask[i].toInt()==0)continue
            var n=0;for(dy in -1..1){val row=i+dy*w;n+=mask[row-1]+mask[row]+mask[row+1]};if(n>=5)core[i]=1}
        val result=ArrayList<Sight>();var inspected=0
        for(y in y0..y1)for(x in x0..x1){val start=y*w+x;if(core[start].toInt()==0)continue
            var read=0;var n=1;core[start]=0;queue[0]=start
            var l=x;var r=x;var t=y;var d=y;var sx=0;var sy=0;var bar=0
            while(read<n){val i=queue[read++];val px=i%w;val py=i/w;l=min(px,l);r=max(px,r);t=min(py,t);d=max(py,d);sx+=px;sy+=py
                val c=p[i];val red=channel(c,16);val green=channel(c,8);val blue=channel(c,0)
                if(red>180 && max(green,blue)<70 || green>180 && max(red,blue)<70)bar++
                for(dy in -1..1)for(dx in -1..1){val j=i+dy*w+dx;if(core[j].toInt()!=0){core[j]=0;queue[n++]=j}}
            }
            val bw=r-l+1;val bh=d-t+1
            if(l==x0 || t==y0 || r==x1 || d==y1 || n<max(14f,unit*unit*.00038f) || n>unit*unit*.07f ||
                min(bw,bh)<3 || max(bw,bh)>unit*.42f || n<.16f*bw*bh)continue
            val cx=sx.toFloat()/n;val cy=sy.toFloat()/n
            if(pad!=null && hypot(cx-pad.x*w,cy-pad.y*h)<pad.r*min(w,h)*1.25f)continue
            if(bw>bh*1.8f && bar>n*.20f && actors.any{cy<it.point.y*h && abs(it.point.x*w-cx)<unit*.17f})continue
            if(++inspected>30)break
            val query=SpritePrint.make(queue,n,p,w)?:continue
            val coarse=refs.map {it to query.coarse(it.print)}.sortedByDescending {it.second}
            var best=0f;var second=0f;var winner:Sprite?=null
            for((ref,base) in coarse){
                if(base+.46f<max(.795f,best-.045f))break
                val score=base+.46f*query.align(ref.print)
                if(score>best){second=best;best=score;winner=ref}else if(score>second)second=score
            }
            val sprite=winner?:continue
            if(best<.80f || best-second<.044f)continue
            // Check for actual body colour near the silhouette, not just the closest character's centre.
            fun contact(actor:Actor?):Boolean {
                val rgb=actor?.color?:return false
                if(hypot(actor.point.x*w-cx,actor.point.y*h-cy)>unit*.30f)return false
                val reach=max(3,(unit*.050f).roundToInt());var votes=0
                for(ey in max(0,t-reach)..min(h-1,d+reach) step 2)for(ex in max(0,l-reach)..min(w-1,r+reach) step 2){
                    if(delta(p[ey*w+ex],rgb)<=40 && ++votes>=3)return true
                };return false
            }
            val first=contact(a);val other=contact(b)
            val grip=when {first && other->Grip.SHARED;first->Grip.FIRST;other->Grip.SECOND;else->Grip.LOOSE}
            result.add(Sight(WeaponMatch(sprite.weapon,best,sprite.print.shape),CharacterPoint(cx/w,cy/h),grip))
        }
        return result.sortedByDescending {it.match.confidence}
    }
}
