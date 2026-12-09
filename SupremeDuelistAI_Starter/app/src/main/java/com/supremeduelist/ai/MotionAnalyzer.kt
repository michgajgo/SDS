package com.supremeduelist.ai

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

data class CharacterPoint(val x: Float, val y: Float)
data class AnalyzedFrame(val timeMs: Long, val bitmap: Bitmap, val cyan: CharacterPoint?, val yellow: CharacterPoint?)
data class AnalysisResult(val frames: List<AnalyzedFrame>)

suspend fun analyzeRecordedVideo(context: Context, uri: Uri): AnalysisResult = withContext(Dispatchers.IO) {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        require(duration > 0L) { "영상 길이를 확인할 수 없습니다." }
        val count = min(180, ((duration + 999L) / 1000L + 1L).toInt())
        val results = ArrayList<AnalyzedFrame>(count)
        for (i in 0 until count) {
            val time = min(i * 1000L, duration)
            val raw = retriever.getFrameAtTime(time * 1000L, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
            val scale = min(1f, 480f / raw.width.toFloat())
            val sample = if (scale < 1f) Bitmap.createScaledBitmap(raw, (raw.width * scale).toInt().coerceAtLeast(1), (raw.height * scale).toInt().coerceAtLeast(1), true) else raw
            if (sample !== raw) raw.recycle()
            results.add(AnalyzedFrame(time, sample, detectBlob(sample, true), detectBlob(sample, false)))
        }
        AnalysisResult(results)
    } finally { retriever.release() }
}

private fun detectBlob(bitmap: Bitmap, cyan: Boolean): CharacterPoint? {
    val w = bitmap.width; val h = bitmap.height
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    val seen = BooleanArray(pixels.size)
    val queue = IntArray(pixels.size)
    var bestCount = 0
    var bestX = 0L; var bestY = 0L
    val left = w / 30; val right = w - left; val top = h / 18; val bottom = h - top
    fun matches(c: Int): Boolean {
        val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
        return if (cyan) r < 115 && g > 145 && b > 145 else r > 175 && g > 145 && b < 135
    }
    for (y in top until bottom) for (x in left until right) {
        val start = y * w + x
        if (seen[start] || !matches(pixels[start])) continue
        var head = 0; var tail = 0; queue[tail++] = start; seen[start] = true
        var count = 0; var sx = 0L; var sy = 0L; var minX = x; var maxX = x; var minY = y; var maxY = y
        while (head < tail) {
            val index = queue[head++]; val px = index % w; val py = index / w
            count++; sx += px; sy += py
            minX = min(minX, px); maxX = max(maxX, px); minY = min(minY, py); maxY = max(maxY, py)
            val ns = intArrayOf(if (px > left) index - 1 else -1, if (px + 1 < right) index + 1 else -1, if (py > top) index - w else -1, if (py + 1 < bottom) index + w else -1)
            for (n in ns) if (n >= 0 && !seen[n] && matches(pixels[n])) { seen[n] = true; queue[tail++] = n }
        }
        val bw = maxX - minX + 1; val bh = maxY - minY + 1
        if (count >= 18 && bw >= 5 && bh >= 8 && bh <= h * 0.72 && bw <= w * 0.55 && count > bestCount) {
            bestCount = count; bestX = sx; bestY = sy
        }
    }
    if (bestCount == 0) return null
    return CharacterPoint((bestX.toFloat() / bestCount / w).coerceIn(0f, 1f), (bestY.toFloat() / bestCount / h).coerceIn(0f, 1f))
}
