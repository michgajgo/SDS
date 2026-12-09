package com.supremeduelist.ai

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class CharacterPoint(val x: Float, val y: Float)
data class AnalyzedFrame(val timeMs: Long, val bitmap: Bitmap, val cyan: CharacterPoint?, val yellow: CharacterPoint?)
data class AnalysisResult(val frames: List<AnalyzedFrame>)

private data class BlobCandidate(
    val point: CharacterPoint,
    val pixelCount: Int,
    val width: Int,
    val height: Int
)

suspend fun analyzeRecordedVideo(context: Context, uri: Uri): AnalysisResult = withContext(Dispatchers.IO) {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        require(duration > 0L) { "영상 길이를 확인할 수 없습니다." }
        val count = min(180, ((duration + 999L) / 1000L + 1L).toInt())
        val results = ArrayList<AnalyzedFrame>(count)
        var previousCyan: CharacterPoint? = null
        var previousYellow: CharacterPoint? = null

        for (i in 0 until count) {
            val time = min(i * 1000L, duration)
            val raw = retriever.getFrameAtTime(time * 1000L, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
            val scale = min(1f, 480f / raw.width.toFloat())
            val sample = if (scale < 1f) {
                Bitmap.createScaledBitmap(raw, (raw.width * scale).toInt().coerceAtLeast(1), (raw.height * scale).toInt().coerceAtLeast(1), true)
            } else raw
            if (sample !== raw) raw.recycle()

            val cyan = detectCharacter(sample, true, previousCyan)
            val yellow = detectCharacter(sample, false, previousYellow)
            if (cyan != null) previousCyan = cyan
            if (yellow != null) previousYellow = yellow
            results.add(AnalyzedFrame(time, sample, cyan, yellow))
        }
        AnalysisResult(results)
    } finally {
        retriever.release()
    }
}

/**
 * Finds color-connected components, ignores the fixed lower-right virtual control,
 * and prefers a plausible stick-figure-shaped region. When a previous point exists,
 * nearby candidates receive a continuity bonus to reduce sudden jumps to HUD elements.
 */
private fun detectCharacter(bitmap: Bitmap, cyan: Boolean, previous: CharacterPoint?): CharacterPoint? {
    val w = bitmap.width
    val h = bitmap.height
    if (w < 2 || h < 2) return null

    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    val seen = BooleanArray(pixels.size)
    val queue = IntArray(pixels.size)
    val candidates = ArrayList<BlobCandidate>()

    val left = w / 30
    val right = w - left
    val top = h / 18
    val bottom = h - h / 30

    fun matches(color: Int): Boolean {
        val r = (color shr 16) and 255
        val g = (color shr 8) and 255
        val b = color and 255
        return if (cyan) {
            r < 125 && g > 140 && b > 145 && b - r > 35
        } else {
            r > 175 && g > 140 && b < 145 && r - b > 55
        }
    }

    for (y in top until bottom) {
        for (x in left until right) {
            val start = y * w + x
            if (seen[start] || !matches(pixels[start])) continue

            var head = 0
            var tail = 0
            queue[tail++] = start
            seen[start] = true

            var count = 0
            var sumX = 0L
            var sumY = 0L
            var minX = x
            var maxX = x
            var minY = y
            var maxY = y

            while (head < tail) {
                val index = queue[head++]
                val px = index % w
                val py = index / w
                count++
                sumX += px
                sumY += py
                minX = min(minX, px)
                maxX = max(maxX, px)
                minY = min(minY, py)
                maxY = max(maxY, py)

                if (px > left) {
                    val n = index - 1
                    if (!seen[n] && matches(pixels[n])) { seen[n] = true; queue[tail++] = n }
                }
                if (px + 1 < right) {
                    val n = index + 1
                    if (!seen[n] && matches(pixels[n])) { seen[n] = true; queue[tail++] = n }
                }
                if (py > top) {
                    val n = index - w
                    if (!seen[n] && matches(pixels[n])) { seen[n] = true; queue[tail++] = n }
                }
                if (py + 1 < bottom) {
                    val n = index + w
                    if (!seen[n] && matches(pixels[n])) { seen[n] = true; queue[tail++] = n }
                }
            }

            val boxW = maxX - minX + 1
            val boxH = maxY - minY + 1
            val centerX = sumX.toFloat() / count / w
            val centerY = sumY.toFloat() / count / h

            // The lower-right blue virtual joystick was repeatedly selected as a false target.
            val isLowerRightControl = centerX > 0.77f && centerY > 0.67f
            val aspect = boxW.toFloat() / boxH.toFloat()
            val plausibleFigure = count >= 18 && boxW >= 4 && boxH >= 8 &&
                boxH <= h * 0.72f && boxW <= w * 0.42f &&
                aspect in 0.08f..1.25f

            if (!isLowerRightControl && plausibleFigure) {
                candidates.add(
                    BlobCandidate(
                        CharacterPoint(centerX.coerceIn(0f, 1f), centerY.coerceIn(0f, 1f)),
                        count,
                        boxW,
                        boxH
                    )
                )
            }
        }
    }

    if (candidates.isEmpty()) return null

    fun score(candidate: BlobCandidate): Float {
        val sizeScore = candidate.pixelCount.toFloat()
        val aspect = candidate.width.toFloat() / candidate.height
        val shapePenalty = abs(aspect - 0.42f) * 80f
        val continuityBonus = previous?.let {
            val dx = candidate.point.x - it.x
            val dy = candidate.point.y - it.y
            val distance = kotlin.math.sqrt(dx * dx + dy * dy)
            // Only a modest bonus: the tracker can recover if a character moves quickly.
            max(0f, 1f - distance / 0.35f) * sizeScore * 0.35f
        } ?: 0f
        return sizeScore + continuityBonus - shapePenalty
    }

    return candidates.maxByOrNull(::score)?.point
}
