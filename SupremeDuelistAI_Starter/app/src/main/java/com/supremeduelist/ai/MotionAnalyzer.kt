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

data class AnalyzedFrame(
    val timeMs: Long,
    val bitmap: Bitmap,
    val first: CharacterPoint?,
    val second: CharacterPoint?,
    val firstEstimate: CharacterPoint? = null,
    val secondEstimate: CharacterPoint? = null,
    val firstColor: Int? = null,
    val secondColor: Int? = null,
    val firstHpRatio: Float? = null,
    val secondHpRatio: Float? = null
)

data class AnalysisResult(
    val frames: List<AnalyzedFrame>,
    val intervalMs: Long,
    val elapsedMs: Long,
    val truncated: Boolean,
    val discoveredFirstColor: Int? = null,
    val discoveredSecondColor: Int? = null
)

internal data class StickmanCandidate(
    val point: CharacterPoint,
    val rgb: Int,
    val pixelCount: Int,
    val boxW: Int,
    val boxH: Int,
    val density: Float,
    val darkOutlineRatio: Float,
    val quality: Float
)

suspend fun analyzeRecordedVideo(
    context: Context,
    uri: Uri,
    fps: Int,
    startMs: Long = 0L,
    seedFirstColor: Int? = null,
    seedSecondColor: Int? = null
): AnalysisResult = withContext(Dispatchers.IO) {
    require(fps in listOf(1, 5, 10))
    val started = SystemClock.elapsedRealtime()
    val interval = 1000L / fps
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        require(duration > 0L) { "영상 길이를 확인할 수 없어요." }
        val begin = startMs.coerceIn(0L, (duration - 1L).coerceAtLeast(0L))
        val end = minOf(duration, begin + 60_000L)

        val sampledFrames = ArrayList<Pair<Long, Bitmap>>()
        val frameCandidates = ArrayList<List<StickmanCandidate>>()

        for (time in begin until end step interval) {
            ensureActive()
            val raw = retriever.getFrameAtTime(time * 1000L, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
            val scale = minOf(1f, 384f / maxOf(raw.width, raw.height))
            val sample = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    raw,
                    (raw.width * scale).toInt().coerceAtLeast(1),
                    (raw.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else raw
            if (sample !== raw) raw.recycle()
            sampledFrames.add(time to sample)
            frameCandidates.add(findStickmanCandidates(sample))
        }

        val (colorA, colorB) = if (seedFirstColor != null && seedSecondColor != null) {
            seedFirstColor to seedSecondColor
        } else {
            discoverPlayerColors(frameCandidates)
        }

        val tracked = trackAcrossFrames(sampledFrames, frameCandidates, colorA, colorB, interval)

        val finalFrames = sampledFrames.mapIndexed { i, (time, sample) ->
            val (a, b) = tracked[i]
            val hpA = a?.let { estimateHpBarAbove(sample, it.point) }
            val hpB = b?.let { estimateHpBarAbove(sample, it.point) }
            val thumbScale = minOf(1f, 240f / maxOf(sample.width, sample.height))
            val thumb = if (thumbScale < 1f) {
                Bitmap.createScaledBitmap(
                    sample,
                    (sample.width * thumbScale).toInt().coerceAtLeast(1),
                    (sample.height * thumbScale).toInt().coerceAtLeast(1),
                    true
                )
            } else sample
            if (thumb !== sample) sample.recycle()
            AnalyzedFrame(
                timeMs = time,
                bitmap = thumb,
                first = a?.point,
                second = b?.point,
                firstColor = a?.rgb ?: colorA,
                secondColor = b?.rgb ?: colorB,
                firstHpRatio = hpA,
                secondHpRatio = hpB
            )
        }

        val reviewed = interpolateSingleGaps(finalFrames, interval)
        AnalysisResult(
            frames = reviewed,
            intervalMs = interval,
            elapsedMs = SystemClock.elapsedRealtime() - started,
            truncated = duration > end,
            discoveredFirstColor = colorA,
            discoveredSecondColor = colorB
        )
    } finally {
        retriever.release()
    }
}

fun retrackLoadedFrames(
    frames: List<AnalyzedFrame>,
    intervalMs: Long,
    seedFirstColor: Int,
    seedSecondColor: Int
): List<AnalyzedFrame> {
    val sampled = frames.map { it.timeMs to it.bitmap }
    val cands = frames.map { findStickmanCandidates(it.bitmap) }
    val tracked = trackAcrossFrames(sampled, cands, seedFirstColor, seedSecondColor, intervalMs)
    val updated = frames.mapIndexed { i, f ->
        val (a, b) = tracked[i]
        f.copy(
            first = a?.point,
            second = b?.point,
            firstEstimate = null,
            secondEstimate = null,
            firstColor = a?.rgb ?: seedFirstColor,
            secondColor = b?.rgb ?: seedSecondColor,
            firstHpRatio = a?.let { estimateHpBarAbove(f.bitmap, it.point) },
            secondHpRatio = b?.let { estimateHpBarAbove(f.bitmap, it.point) }
        )
    }
    return interpolateSingleGaps(updated, intervalMs)
}

fun sampleColorAt(bitmap: Bitmap, normX: Float, normY: Float): Int? {
    val cx = (normX * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
    val cy = (normY * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
    var bestRgb: Int? = null
    var bestSat = -1
    for (dy in -4..4) {
        for (dx in -4..4) {
            val px = (cx + dx).coerceIn(0, bitmap.width - 1)
            val py = (cy + dy).coerceIn(0, bitmap.height - 1)
            val c = bitmap.getPixel(px, py) and 0xFFFFFF
            val r = (c shr 16) and 255
            val g = (c shr 8) and 255
            val b = c and 255
            if (maxOf(r, g, b) < 60) continue
            val sat = maxOf(r, g, b) - minOf(r, g, b)
            if (sat > bestSat) {
                bestSat = sat
                bestRgb = c
            }
        }
    }
    return bestRgb
}

private fun interpolateSingleGaps(frames: List<AnalyzedFrame>, interval: Long): List<AnalyzedFrame> {
    return frames.mapIndexed { i, frame ->
        fun estimate(first: Boolean): CharacterPoint? {
            fun point(f: AnalyzedFrame) = if (first) f.first else f.second
            if (point(frame) != null) return null
            val left = frames.getOrNull(i - 1) ?: return null
            val right = frames.getOrNull(i + 1) ?: return null
            if (right.timeMs - left.timeMs != interval * 2) return null
            val a = point(left) ?: return null
            val b = point(right) ?: return null
            if (dist(a, b) > minOf(0.22f, 0.06f + interval / 2200f)) return null
            return CharacterPoint((a.x + b.x) / 2f, (a.y + b.y) / 2f)
        }
        frame.copy(firstEstimate = estimate(true), secondEstimate = estimate(false))
    }
}

private fun dist(a: CharacterPoint, b: CharacterPoint) = hypot(a.x - b.x, a.y - b.y)
private fun ch(rgb: Int, shift: Int) = (rgb shr shift) and 255
private fun colorDiff(a: Int, b: Int) = maxOf(abs(ch(a, 16) - ch(b, 16)), abs(ch(a, 8) - ch(b, 8)), abs(ch(a, 0) - ch(b, 0)))
private fun lightness(rgb: Int) = (ch(rgb, 16) * 3 + ch(rgb, 8) * 6 + ch(rgb, 0)) / 10
private fun maxChannel(rgb: Int) = maxOf(ch(rgb, 16), ch(rgb, 8), ch(rgb, 0))
private fun saturation(rgb: Int) = maxChannel(rgb) - minOf(ch(rgb, 16), ch(rgb, 8), ch(rgb, 0))

/**
 * Finds Supreme Duelist Stickman candidates without hardcoding cyan/yellow.
 * Checks 1px and 2px outside component edges for the dark stickman outline so
 * anti-aliased borders do not hide the character, and scores branching limb density.
 */
internal fun findStickmanCandidates(bitmap: Bitmap): List<StickmanCandidate> {
    val w = bitmap.width
    val h = bitmap.height
    if (w < 8 || h < 8) return emptyList()

    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    val seen = BooleanArray(pixels.size)
    val queue = IntArray(pixels.size)
    val found = ArrayList<StickmanCandidate>()

    for (start in pixels.indices) {
        if (seen[start]) continue
        val seed = pixels[start]
        if (maxChannel(seed) < 60) {
            seen[start] = true
            continue
        }

        var head = 0
        var tail = 1
        queue[0] = start
        seen[start] = true

        var x0 = w; var x1 = 0; var y0 = h; var y1 = 0
        var sx = 0L; var sy = 0L
        var sr = 0L; var sg = 0L; var sb = 0L
        var edge = 0
        var darkEdge = 0

        while (head < tail) {
            val i = queue[head++]
            val x = i % w
            val y = i / w
            if (x < x0) x0 = x
            if (x > x1) x1 = x
            if (y < y0) y0 = y
            if (y > y1) y1 = y
            val p = pixels[i]
            sx += x; sy += y
            sr += ch(p, 16); sg += ch(p, 8); sb += ch(p, 0)

            // 4-neighbors with 1px + 2px dark outline probe
            fun checkNeighbor(nx: Int, ny: Int, nx2: Int, ny2: Int) {
                if (nx < 0 || nx >= w || ny < 0 || ny >= h) return
                val ni = ny * w + nx
                val np = pixels[ni]
                if (colorDiff(seed, np) <= 45 && maxChannel(np) >= 60) {
                    if (!seen[ni]) {
                        seen[ni] = true
                        queue[tail++] = ni
                    }
                } else {
                    edge++
                    var isDark = maxChannel(np) < 80 || lightness(np) < 60
                    if (!isDark && nx2 in 0 until w && ny2 in 0 until h) {
                        val np2 = pixels[ny2 * w + nx2]
                        if (maxChannel(np2) < 80 || lightness(np2) < 60) isDark = true
                    }
                    if (isDark) darkEdge++
                }
            }
            checkNeighbor(x - 1, y, x - 2, y)
            checkNeighbor(x + 1, y, x + 2, y)
            checkNeighbor(x, y - 1, x, y - 2)
            checkNeighbor(x, y + 1, x, y + 2)
        }

        val bw = x1 - x0 + 1
        val bh = y1 - y0 + 1
        if (tail < 14 || bw < 4 || bh < 6 || bw > w * 0.36f || bh > h * 0.65f) continue

        val density = tail.toFloat() / (bw * bh)
        val aspect = bw.toFloat() / bh.toFloat()
        val darkRatio = darkEdge.toFloat() / edge.coerceAtLeast(1)
        if (darkRatio < 0.34f) continue
        if (aspect > 2.4f && density > 0.55f) continue // HP bars / horizontal UI bars
        if (y1 >= h - 2 && bh > h * 0.18f) continue // ground/truck edge touching bottom

        val cx = sx.toFloat() / tail / w
        val cy = sy.toFloat() / tail / h
        // Reject top-left pause icon or solid circular UI controls
        if (cx < 0.12f && cy < 0.15f && aspect in 0.7f..1.4f && density > 0.55f) continue

        val avgRgb = ((sr / tail).toInt() shl 16) or ((sg / tail).toInt() shl 8) or (sb / tail).toInt()
        val branchScore = maxOf(0f, 1f - abs(density - 0.34f) * 1.8f)
        val satScore = saturation(avgRgb) / 255f
        val sizeScore = minOf(1f, tail / 110f) * minOf(1f, bh / (h * 0.14f))
        val quality = darkRatio * 2.2f + branchScore * 1.5f + satScore * 1.4f + sizeScore * 0.8f

        found.add(
            StickmanCandidate(
                point = CharacterPoint(cx.coerceIn(0f, 1f), cy.coerceIn(0f, 1f)),
                rgb = avgRgb,
                pixelCount = tail,
                boxW = bw,
                boxH = bh,
                density = density,
                darkOutlineRatio = darkRatio,
                quality = quality
            )
        )
    }

    return found.sortedByDescending { it.quality }.take(32)
}

private fun discoverPlayerColors(frameCandidates: List<List<StickmanCandidate>>): Pair<Int?, Int?> {
    var bestScore = -1f
    var bestPair: Pair<Int?, Int?> = null to null
    for (cands in frameCandidates) {
        val top = cands.filter { it.quality >= 3.2f && saturation(it.rgb) >= 35 }.take(8)
        for (i in top.indices) {
            for (j in i + 1 until top.size) {
                val a = top[i]
                val b = top[j]
                if (dist(a.point, b.point) < 0.10f) continue
                // Two stickmen in a match usually have comparable vertical height
                val sizeRatio = minOf(a.boxH, b.boxH).toFloat() / maxOf(a.boxH, b.boxH).coerceAtLeast(1)
                val colorSeparation = colorDiff(a.rgb, b.rgb) / 255f
                val pairScore = a.quality + b.quality + sizeRatio * 1.2f + colorSeparation * 0.8f
                if (pairScore > bestScore) {
                    bestScore = pairScore
                    bestPair = if (a.point.x <= b.point.x) a.rgb to b.rgb else b.rgb to a.rgb
                }
            }
        }
    }
    return bestPair
}

private fun trackAcrossFrames(
    sampledFrames: List<Pair<Long, Bitmap>>,
    frameCandidates: List<List<StickmanCandidate>>,
    colorA: Int?,
    colorB: Int?,
    intervalMs: Long
): List<Pair<StickmanCandidate?, StickmanCandidate?>> {
    var prevA: StickmanCandidate? = null
    var prevB: StickmanCandidate? = null
    var prevTimeA = -1L
    var prevTimeB = -1L

    return sampledFrames.mapIndexed { idx, (time, _) ->
        val rawCands = frameCandidates[idx]
        val candsA = mergeFragmentsForColor(rawCands, colorA, prevA?.point)
        val candsB = mergeFragmentsForColor(rawCands, colorB, prevB?.point)

        fun pickBest(
            list: List<StickmanCandidate>,
            targetColor: Int?,
            prev: StickmanCandidate?,
            prevTime: Long,
            excludePoint: CharacterPoint?
        ): StickmanCandidate? {
            if (list.isEmpty()) return null
            var best: StickmanCandidate? = null
            var bestScore = Float.NEGATIVE_INFINITY
            val age = if (prevTime >= 0L) (time - prevTime).coerceAtLeast(intervalMs) else intervalMs
            val maxReach = minOf(0.45f, 0.08f + age / 2500f)

            for (c in list) {
                if (excludePoint != null && dist(c.point, excludePoint) < 0.03f) continue
                val colorScore = if (targetColor != null) {
                    val cd = colorDiff(c.rgb, targetColor) / 255f
                    if (cd > 0.34f) continue
                    (1f - cd) * 3.0f
                } else 0f
                val continuity = if (prev != null) {
                    val d = dist(prev.point, c.point)
                    if (d > maxReach && (targetColor == null || colorDiff(c.rgb, targetColor) > 45)) continue
                    maxOf(0f, 1f - d / maxReach) * 1.6f
                } else 0f
                val total = c.quality * 0.7f + colorScore + continuity
                if (total > bestScore) {
                    bestScore = total
                    best = c
                }
            }
            return best
        }

        val chosenA = pickBest(candsA, colorA, prevA, prevTimeA, null)
        val chosenB = pickBest(candsB, colorB, prevB, prevTimeB, chosenA?.point)
        if (chosenA != null) { prevA = chosenA; prevTimeA = time }
        if (chosenB != null) { prevB = chosenB; prevTimeB = time }
        chosenA to chosenB
    }
}

/**
 * When a weapon cuts across a stickman (splitting head and limbs into 2+ fragments),
 * merge nearby fragments that share the target player's color into one candidate.
 */
private fun mergeFragmentsForColor(
    cands: List<StickmanCandidate>,
    targetColor: Int?,
    nearPoint: CharacterPoint?
): List<StickmanCandidate> {
    if (targetColor == null) return cands
    val matching = cands.filter { colorDiff(it.rgb, targetColor) <= 65 }
    if (matching.size <= 1) return cands
    val merged = ArrayList<StickmanCandidate>(cands)
    for (seed in matching) {
        if (nearPoint != null && dist(seed.point, nearPoint) > 0.32f) continue
        val cluster = matching.filter { dist(seed.point, it.point) <= 0.085f }
        if (cluster.size < 2) continue
        val totalPx = cluster.sumOf { it.pixelCount }
        val mx = cluster.sumOf { (it.point.x * it.pixelCount).toDouble() }.toFloat() / totalPx
        val my = cluster.sumOf { (it.point.y * it.pixelCount).toDouble() }.toFloat() / totalPx
        val avgDark = cluster.map { it.darkOutlineRatio }.average().toFloat()
        val maxQual = cluster.maxOf { it.quality } + 0.5f
        merged.add(
            StickmanCandidate(
                point = CharacterPoint(mx, my),
                rgb = targetColor,
                pixelCount = totalPx,
                boxW = seed.boxW,
                boxH = seed.boxH,
                density = 0.30f,
                darkOutlineRatio = avgDark,
                quality = maxQual
            )
        )
    }
    return merged
}

/**
 * Looks in a small band directly above a stickman's head/body for the horizontal
 * green/red HP bar and estimates its fill ratio if clearly visible.
 */
internal fun estimateHpBarAbove(bitmap: Bitmap, point: CharacterPoint): Float? {
    val w = bitmap.width
    val h = bitmap.height
    val cx = (point.x * w).toInt().coerceIn(0, w - 1)
    val cy = (point.y * h).toInt().coerceIn(0, h - 1)
    val yStart = (cy - (h * 0.14f).toInt()).coerceAtLeast(0)
    val yEnd = (cy - (h * 0.02f).toInt()).coerceAtLeast(yStart)
    val xStart = (cx - (w * 0.06f).toInt()).coerceAtLeast(0)
    val xEnd = (cx + (w * 0.06f).toInt()).coerceAtMost(w - 1)

    var bestRowGreen = 0
    var bestRowSpan = 0
    for (y in yStart..yEnd) {
        var greenCount = 0
        var darkSpan = 0
        for (x in xStart..xEnd) {
            val c = bitmap.getPixel(x, y)
            val r = (c shr 16) and 255
            val g = (c shr 8) and 255
            val b = c and 255
            if (g > 150 && r < 110 && b < 110) greenCount++
            if (maxOf(r, g, b) < 75 || (g > 150 && r < 110 && b < 110)) darkSpan++
        }
        if (greenCount > bestRowGreen && darkSpan >= greenCount) {
            bestRowGreen = greenCount
            bestRowSpan = darkSpan
        }
    }
    if (bestRowGreen < 4 || bestRowSpan < 6) return null
    return (bestRowGreen.toFloat() / bestRowSpan.toFloat()).coerceIn(0f, 1f)
}
