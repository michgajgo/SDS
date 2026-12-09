package com.supremeduelist.ai

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot

data class CharacterPoint(val x: Float, val y: Float)
data class AnalyzedFrame(val timeMs: Long, val bitmap: Bitmap, val first: CharacterPoint?, val second: CharacterPoint?,
    val firstEstimate: CharacterPoint? = null, val secondEstimate: CharacterPoint? = null,
    val firstColor: Int? = null, val secondColor: Int? = null)
data class AnalysisResult(val frames: List<AnalyzedFrame>, val intervalMs: Long, val elapsedMs: Long, val truncated: Boolean)

suspend fun analyzeRecordedVideo(context: Context, uri: Uri, fps: Int, startMs: Long = 0): AnalysisResult = withContext(Dispatchers.IO) {
    require(fps in listOf(1, 5, 10))
    val started = SystemClock.elapsedRealtime()
    val interval = 1000L / fps
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        require(duration > 0L) { "영상 길이를 확인할 수 없어요." }
        val begin = startMs.coerceIn(0, duration - 1)
        val end = minOf(duration, begin + 60_000L)
        val tracker = AdaptiveTracker()
        val frames = ArrayList<AnalyzedFrame>()
        for (time in begin until end step interval) {
            ensureActive()
            val raw = retriever.getFrameAtTime(time * 1000, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
            val scale = minOf(1f, 384f / maxOf(raw.width, raw.height))
            val sample = if (scale < 1f) Bitmap.createScaledBitmap(raw, (raw.width * scale).toInt().coerceAtLeast(1),
                (raw.height * scale).toInt().coerceAtLeast(1), true) else raw
            val (a, b) = tracker.update(findCandidates(sample), time)
            val thumbScale = minOf(1f, 240f / maxOf(sample.width, sample.height))
            val thumb = if (thumbScale < 1f) Bitmap.createScaledBitmap(sample, (sample.width * thumbScale).toInt().coerceAtLeast(1),
                (sample.height * thumbScale).toInt().coerceAtLeast(1), true) else sample
            if (sample !== raw) raw.recycle()
            if (thumb !== sample) sample.recycle()
            frames.add(AnalyzedFrame(time, thumb, a?.point, b?.point, firstColor = a?.rgb, secondColor = b?.rgb))
        }
        val reviewed = frames.mapIndexed { i, frame ->
            fun estimate(first: Boolean): CharacterPoint? {
                fun point(f: AnalyzedFrame) = if (first) f.first else f.second
                if (point(frame) != null) return null
                val left = frames.getOrNull(i - 1) ?: return null
                val right = frames.getOrNull(i + 1) ?: return null
                if (right.timeMs - left.timeMs != interval * 2) return null
                val a = point(left) ?: return null
                val b = point(right) ?: return null
                if (dist(a, b) > minOf(0.18f, 0.04f + interval / 2600f)) return null
                return CharacterPoint((a.x + b.x) / 2, (a.y + b.y) / 2)
            }
            frame.copy(firstEstimate = estimate(true), secondEstimate = estimate(false))
        }
        AnalysisResult(reviewed, interval, SystemClock.elapsedRealtime() - started, duration > end)
    } finally { retriever.release() }
}

private data class Candidate(val point: CharacterPoint, val rgb: Int, val quality: Float)
private fun dist(a: CharacterPoint, b: CharacterPoint) = hypot(a.x - b.x, a.y - b.y)
private fun channel(rgb: Int, shift: Int) = (rgb shr shift) and 255
private fun difference(a: Int, b: Int) = maxOf(abs(channel(a, 16) - channel(b, 16)), abs(channel(a, 8) - channel(b, 8)), abs(channel(a, 0) - channel(b, 0)))
private fun lightness(rgb: Int) = (channel(rgb, 16) * 3 + channel(rgb, 8) * 6 + channel(rgb, 0)) / 10

// Segment similarly colored regions without assuming any player palette. Outline contrast and
// elongated or branching shapes rank above solid scenery, buttons and isolated projectiles.
private fun findCandidates(bitmap: Bitmap): List<Candidate> {
    val w = bitmap.width; val h = bitmap.height
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    val seen = BooleanArray(pixels.size)
    val queue = IntArray(pixels.size)
    val found = ArrayList<Candidate>()
    for (start in pixels.indices) {
        if (seen[start]) continue
        val seed = pixels[start]
        val lum = lightness(seed)
        var head = 0; var tail = 1; queue[0] = start; seen[start] = true
        var x0 = w; var x1 = 0; var y0 = h; var y1 = 0
        var sx = 0; var sy = 0; var sr = 0; var sg = 0; var sb = 0
        var edge = 0; var outline = 0
        fun visit(n: Int) {
            val pixel = pixels[n]
            if (difference(seed, pixel) <= 34) {
                if (!seen[n]) { seen[n] = true; queue[tail++] = n }
            } else {
                edge++
                if (if (lum >= 60) lightness(pixel) < lum * 0.66f else lightness(pixel) - lum > 48) outline++
            }
        }
        while (head < tail) {
            val i = queue[head++]; val x = i % w; val y = i / w
            x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y)
            sx += x; sy += y; sr += channel(pixels[i], 16); sg += channel(pixels[i], 8); sb += channel(pixels[i], 0)
            if (x > 0) visit(i - 1); if (x < w - 1) visit(i + 1)
            if (y > 0) visit(i - w); if (y < h - 1) visit(i + w)
        }
        val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
        val outlineRatio = outline.toFloat() / edge.coerceAtLeast(1)
        if (tail < 8 || bw < 2 || bh < 5 || bw > w * .40f || bh > h * .70f || outlineRatio < .16f) continue
        val density = tail.toFloat() / (bw * bh)
        val ratio = bw.toFloat() / bh
        if (ratio !in .09f..2.05f || density > .92f) continue
        val p = CharacterPoint(sx.toFloat() / tail / w, sy.toFloat() / tail / h)
        if (p.x > .76f && p.y > .67f && ratio in .76f..1.30f && density > .62f && bh > h * .055f) continue
        val color = (sr / tail shl 16) or (sg / tail shl 8) or (sb / tail)
        val quality = outlineRatio * 1.6f + (1 - density) * .35f + minOf(bh / (h * .16f), 1f) + minOf(tail / 38f, 1f)
        found.add(Candidate(p, color, quality))
    }
    return found.sortedByDescending { it.quality }.take(28)
}

private class AdaptiveTracker {
    private data class Track(val last: Candidate, val time: Long)
    private var first: Track? = null
    private var second: Track? = null

    fun update(candidates: List<Candidate>, time: Long): Pair<Candidate?, Candidate?> {
        val a = first; val b = second
        if (a == null || b == null) {
            val seedA = candidates.firstOrNull { it.quality >= 2.2f } ?: return null to null
            val seedB = candidates.firstOrNull { it.quality >= 2.2f && dist(it.point, seedA.point) > .13f } ?: return null to null
            val pair = if (seedA.point.x < seedB.point.x) seedA to seedB else seedB to seedA
            first = Track(pair.first, time); second = Track(pair.second, time)
            return pair
        }
        fun score(track: Track, candidate: Candidate?): Float {
            if (candidate == null) return 0f
            val age = time - track.time
            val d = dist(track.last.point, candidate.point)
            val colorDistance = difference(track.last.rgb, candidate.rgb) / 255f
            val reach = minOf(.39f, .055f + age / 3800f)
            if (d > reach && (age < 900 || colorDistance > .15f)) return -100f
            if (age > 1600 && colorDistance > .23f) return -100f
            return candidate.quality * .46f + 1.05f - d / reach - colorDistance * 2.5f
        }
        val options = listOf(null) + candidates
        val scoresA = options.map { score(a, it) }; val scoresB = options.map { score(b, it) }
        val pairs = options.indices.flatMap { i -> options.indices.mapNotNull { j ->
            val x = options[i]; val y = options[j]
            if (x != null && y != null && (i == j || dist(x.point, y.point) < .037f)) null
            else Triple(i, j, scoresA[i] + scoresB[j])
        } }
        val best = pairs.maxBy { it.third }
        // If a different identity assignment is nearly as plausible, leave that track unobserved.
        fun near(other: Candidate?, here: Candidate?): Boolean = if (other == null || here == null) other == here else dist(other.point, here.point) <= .035f
        val nextA = options[best.first]?.takeUnless { current -> pairs.any { it.third >= best.third - .16f && !near(options[it.first], current) } }
        val nextB = options[best.second]?.takeUnless { current -> pairs.any { it.third >= best.third - .16f && !near(options[it.second], current) } }
        if (nextA != null) first = Track(nextA, time)
        if (nextB != null) second = Track(nextB, time)
        return nextA to nextB
    }
}
