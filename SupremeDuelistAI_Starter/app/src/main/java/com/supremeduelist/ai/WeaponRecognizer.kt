package com.supremeduelist.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory

data class WeaponMatch(val weapon:WeaponEntry,val confidence:Float,val shapeClass:String="",
                       val topCandidates:List<Pair<WeaponEntry,Float>> = emptyList())

/** Only corroborated observations enter a player's loadout. A missing frame is not a vote
 * for a second-place icon and evidence expires after two missed weapon samples. */
class WeaponVoteTracker {
    private var candidate:Int?=null;private var repeats=0;private var misses=0
    private var held:WeaponMatch?=null
    fun reset(){candidate=null;repeats=0;misses=0;held=null}
    fun update(match:WeaponMatch?):WeaponMatch? {
        if(match==null){candidate=null;repeats=0;if(++misses>=2)held=null;return held}
        misses=0
        if(candidate==match.weapon.id)repeats++ else {candidate=match.weapon.id;repeats=1}
        if(held?.weapon?.id!=match.weapon.id)held=null
        if(repeats>=2)held=match
        return held
    }
}

object WeaponRecognizer {
    @Volatile private var sprites:List<Sprite>?=null
    private val work=object:ThreadLocal<WeaponSight>(){override fun initialValue()=WeaponSight()}
    fun loadIcon(context:Context,weaponId:Int):Bitmap? = runCatching {
        context.assets.open("weapons/$weaponId.png").use {BitmapFactory.decodeStream(it)}
    }.getOrNull()
    @Synchronized private fun library(context:Context):List<Sprite>{
        sprites?.let {return it}
        return WeaponRepository.load(context).mapNotNull {weapon->
            val im=loadIcon(context,weapon.id)?:return@mapNotNull null
            val w=im.width;val h=im.height;val p=IntArray(w*h);im.getPixels(p,0,w,0,0,w,h);im.recycle()
            val idx=IntArray(p.size);var n=0
            for(i in p.indices){val c=p[i]
                if(c ushr 24>100 && maxOf((c ushr 16) and 255,(c ushr 8) and 255,c and 255)>39)idx[n++]=i}
            SpritePrint.make(idx,n,p,w)?.let {Sprite(weapon,it)}
        }.also {sprites=it}
    }
    fun getAllShapeClasses(context:Context)=library(context).associate {it.weapon.id to it.print.shape}
    internal fun inspect(context:Context,p:IntArray,w:Int,h:Int,a:Actor?,b:Actor?,pad:Pad?=null)=
        work.get()!!.inspect(p,w,h,library(context),a,b,pad)

    internal fun inspect(context:Context,bitmap:Bitmap,a:Actor?,b:Actor?):List<Sight> {
        val (w,h)=analysisSize(bitmap.width,bitmap.height)
        val im=if(w==bitmap.width && h==bitmap.height)bitmap else Bitmap.createScaledBitmap(bitmap,w,h,true)
        val p=IntArray(w*h);im.getPixels(p,0,w,0,0,w,h);if(im!==bitmap)im.recycle()
        return inspect(context,p,w,h,a,b)
    }
}
