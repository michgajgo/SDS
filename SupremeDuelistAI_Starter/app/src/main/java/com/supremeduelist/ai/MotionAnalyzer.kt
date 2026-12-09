package com.supremeduelist.ai

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class CharacterPoint(val x: Float, val y: Float)
data class AnalyzedFrame(val timeMs: Long, val bitmap: Bitmap, val cyan: CharacterPoint?, val yellow: CharacterPoint?,
    val cyanEstimate: CharacterPoint? = null, val yellowEstimate: CharacterPoint? = null)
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
        val count = min(180L, (duration - 1L) / 1000L + 1L).toInt()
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
            previousCyan = cyan
            previousYellow = yellow
            results.add(AnalyzedFrame(time, sample, cyan, yellow))
        }
        AnalysisResult(results.mapIndexed { index, frame ->
            fun estimate(cyan: Boolean): CharacterPoint? {
                fun point(f: AnalyzedFrame) = if (cyan) f.cyan else f.yellow
                if (point(frame) != null) return null
                val before = results.getOrNull(index - 1) ?: return null
                val after = results.getOrNull(index + 1) ?: return null
                if (after.timeMs - before.timeMs != 2000L) return null
                val a = point(before) ?: return null
                val b = point(after) ?: return null
                if (hypot(a.x - b.x, a.y - b.y) > 0.20f) return null
                return CharacterPoint((a.x + b.x) / 2, (a.y + b.y) / 2)
            }
            frame.copy(cyanEstimate = estimate(true), yellowEstimate = estimate(false))
        })
    } finally {
        retriever.release()
    }
}

/**
 * Finds color-connected components, rejects compact control-like shapes,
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

    val left = 0
    val right = w
    val top = 0
    val bottom = h

    fun matches(color: Int): Boolean {
        val r = (color shr 16) and 255
        val g = (color shr 8) and 255
        val b = color and 255
        return if (cyan) {
            r < 125 && g > 140 && b > 145 && g - r > 65 && b - r > 60 && b - g < 58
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

            val aspect = boxW.toFloat() / boxH.toFloat()
            val density = count.toFloat() / (boxW * boxH)
            val controlLike = cyan && centerX > 0.77f && centerY > 0.67f &&
                aspect in 0.76f..1.28f && density > 0.60f && boxH > h * 0.055f
            if (!controlLike && count >= 4 && boxH <= h * 0.72f && boxW <= w * 0.42f) {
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
        val shapePenalty = if (aspect > 1.25f) (aspect - 1.25f) * 24f else 0f
        val continuityBonus = previous?.let {
            val dx = candidate.point.x - it.x
            val dy = candidate.point.y - it.y
            val distance = kotlin.math.sqrt(dx * dx + dy * dy)
            // Only a modest bonus: the tracker can recover if a character moves quickly.
            max(0f, 1f - distance / 0.35f) * sizeScore * 0.35f
        } ?: 0f
        return sizeScore + continuityBonus - shapePenalty
    }

    val strong = candidates.filter { it.pixelCount >= 13 && it.height >= 6 && it.width >= 2 &&
        (it.width.toFloat() / it.height) in 0.08f..1.75f }
    val nearby = if (previous == null) emptyList() else candidates.filter {
        hypot(it.point.x - previous.x, it.point.y - previous.y) <= 0.19f
    }.sortedByDescending { it.pixelCount }.take(64)
    val grouped = if (previous == null) emptyList() else nearby.mapNotNull { seed ->
        if (hypot(seed.point.x - previous.x, seed.point.y - previous.y) > 0.17f) return@mapNotNull null
        val parts = nearby.filter { hypot(seed.point.x - it.point.x, seed.point.y - it.point.y) <= 0.035f }
        val total = parts.sumOf { it.pixelCount }
        val height = ((parts.maxOf { it.point.y } - parts.minOf { it.point.y }) * h).toInt() + seed.height
        if (parts.size < 2 || total < 14 || height < 7) return@mapNotNull null
        val x = parts.sumOf { (it.point.x * it.pixelCount).toDouble() }.toFloat() / total
        val y = parts.sumOf { (it.point.y * it.pixelCount).toDouble() }.toFloat() / total
        BlobCandidate(CharacterPoint(x, y), total, seed.width, height)
    }
    return (strong + grouped).maxByOrNull(::score)?.point
}
