package com.supremeduelist.ai

import java.nio.ByteBuffer

/** The ImageReader plane need not include padding following its LAST row. Do not
 * ask Bitmap.copyPixelsFromBuffer for bytes outside that limit. */
internal fun packRgba(source:ByteBuffer,w:Int,h:Int,row:Int,stride:Int,out:ByteBuffer):ByteBuffer? {
    val s=source.duplicate();val start=s.position();val end=s.limit();val tight=w*4
    if(w<=0 || h<=0 || stride<4 || row<(w-1)*stride+4 ||
        start.toLong()+(h-1L)*row+(w-1L)*stride+4>end || out.capacity()<tight*h)return null
    if(stride==4 && row==tight)return s
    out.clear()
    for(y in 0 until h){
        val pos=start+y*row
        if(stride==4){s.limit(end);s.position(pos);s.limit(pos+tight);out.put(s)}
        else for(x in 0 until w){val off=pos+x*stride;for(i in 0..3)out.put(s.get(off+i))}
    }
    out.flip();return out
}

/** Side of the square mirror buffer: as detailed as the old landscape analysis frame. */
internal fun mirrorSide(w:Int,h:Int):Int=analysisSize(w,h).let {maxOf(16,it.first,it.second)}

/** Android scales the whole display to fit the square and centres it. Returns that picture's
 * x, y, width and height, or null while the bars still hold the previous orientation. */
internal fun mirroredContent(p:IntArray,side:Int,dw:Int,dh:Int):IntArray? {
    if(dw<1 || dh<1 || p.size<side*side)return null
    val scale=minOf(side/dw.toFloat(),side/dh.toFloat())
    val w=Math.round(scale*dw).coerceIn(1,side);val h=Math.round(scale*dh).coerceIn(1,side)
    val x0=if(w==side)0 else (side-w)/2;val y0=if(h==side)0 else (side-h)/2
    fun empty(c:Int)=(c ushr 24)<16 || maxOf((c ushr 16) and 255,(c ushr 8) and 255,c and 255)<12
    var seen=0;var filled=0
    fun probe(x:Int,y:Int){seen++;if(!empty(p[y*side+x]))filled++}
    val step=maxOf(1,side/96)
    if(y0>=3)for(y in 0 until y0-1 step step)for(x in 0 until side step step){probe(x,y);probe(x,side-1-y)}
    if(x0>=3)for(x in 0 until x0-1 step step)for(y in 0 until side step step){probe(x,y);probe(side-1-x,y)}
    if(seen>0 && filled>seen*.03f)return null
    return intArrayOf(x0,y0,w,h)
}
