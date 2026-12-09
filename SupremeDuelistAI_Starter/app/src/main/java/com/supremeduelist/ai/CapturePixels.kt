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
