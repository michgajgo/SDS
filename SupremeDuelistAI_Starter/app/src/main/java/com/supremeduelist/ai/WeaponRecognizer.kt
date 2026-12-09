package com.supremeduelist.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class WeaponMatch(
    val weapon: WeaponEntry,
    val confidence: Float,
    val shapeClass: String = "",
    val topCandidates: List<Pair<WeaponEntry, Float>> = emptyList()
)

private data class WeaponFeature(
    val bins: FloatArray,      // 18 hue bins + 6 neutral/luminance bins = 24 dims
    val elongation: Float,     // rotation-invariant PCA major/minor ratio (>= 1f)
    val compactness: Float,    // area / ellipse area (0..1+)
    val meanSat: Float,        // average saturation (0..1)
    val neonRatio: Float,      // vivid glowing pixel ratio (0..1)
    val darkRatio: Float,      // dark metallic pixel ratio (0..1)
    val shapeClass: String     // 장검·창형 / 중형·원거리형 / 구체·방패형 / 특수·곡선형
)

private data class WeaponSignature(
    val weapon: WeaponEntry,
    val feature: WeaponFeature
)

/**
 * Accumulates weapon recognition scores over multiple frames so single-frame
 * effects or motion blur do not cause wild flicker.
 */
class WeaponVoteTracker {
    private val scores = LinkedHashMap<Int, Float>()
    private val weaponsById = LinkedHashMap<Int, WeaponEntry>()
    private var lastShapeClass: String = ""

    fun reset() {
        scores.clear()
        weaponsById.clear()
        lastShapeClass = ""
    }

    fun update(match: WeaponMatch?): WeaponMatch? {
        // Decay existing votes slightly so weapon swaps are still detected
        val keys = scores.keys.toList()
        for (k in keys) {
            val decayed = (scores[k] ?: 0f) * 0.82f
            if (decayed < 0.03f) scores.remove(k) else scores[k] = decayed
        }
        if (match != null) {
            lastShapeClass = match.shapeClass
            val candidates = if (match.topCandidates.isNotEmpty()) match.topCandidates else listOf(match.weapon to match.confidence)
            for ((w, conf) in candidates) {
                weaponsById[w.id] = w
                scores[w.id] = (scores[w.id] ?: 0f) + conf * conf
            }
        }
        if (scores.isEmpty()) return match
        val sorted = scores.entries.sortedByDescending { it.value }
        val total = sorted.sumOf { it.value.toDouble() }.toFloat().coerceAtLeast(1e-4f)
        val top3 = sorted.take(3).mapNotNull { (id, sc) ->
            weaponsById[id]?.let { it to (sc / total).coerceIn(0f, 1f) }
        }
        val best = top3.firstOrNull() ?: return match
        return WeaponMatch(
            weapon = best.first,
            confidence = best.second,
            shapeClass = lastShapeClass,
            topCandidates = top3
        )
    }
}

object WeaponRecognizer {
    @Volatile
    private var signatures: List<WeaponSignature>? = null

    fun loadIcon(context: Context, weaponId: Int): Bitmap? = runCatching {
        context.assets.open("weapons/$weaponId.png").use { BitmapFactory.decodeStream(it) }
    }.getOrNull()

    fun getShapeClass(context: Context, weaponId: Int): String {
        val sig = ensureSignatures(context).find { it.weapon.id == weaponId }
        return sig?.feature?.shapeClass ?: "미분류"
    }

    fun getAllShapeClasses(context: Context): Map<Int, String> {
        return ensureSignatures(context).associate { it.weapon.id to it.feature.shapeClass }
    }

    private fun ensureSignatures(context: Context): List<WeaponSignature> {
        signatures?.let { return it }
        val weapons = WeaponRepository.load(context)
        val built = weapons.mapNotNull { w ->
            val bmp = loadIcon(context, w.id) ?: return@mapNotNull null
            val feat = extractIconFeature(bmp)
            bmp.recycle()
            if (feat != null) WeaponSignature(w, feat) else null
        }
        signatures = built
        return built
    }

    /**
     * Extracts the largest non-background, non-body weapon pixel cluster around a stickman
     * and matches both its 24-bin HSV color distribution and rotation-invariant PCA shape
     * (elongation, compactness, neon/metallic profile) against all 66 real weapon icons.
     */
    fun identifyNearCharacter(
        context: Context,
        frame: Bitmap,
        point: CharacterPoint?,
        bodyColor: Int?,
        opponent: CharacterPoint? = null
    ): WeaponMatch? {
        if (point == null) return null
        val sigs = ensureSignatures(context)
        if (sigs.isEmpty()) return null

        val w = frame.width
        val h = frame.height
        val cx = (point.x * w).toInt().coerceIn(0, w - 1)
        val cy = (point.y * h).toInt().coerceIn(0, h - 1)
        val rx = max(16, (w * 0.13f).toInt())
        val ry = max(18, (h * 0.16f).toInt())
        val x0 = (cx - rx).coerceAtLeast(0)
        val x1 = (cx + rx).coerceAtMost(w - 1)
        val y0 = (cy - ry).coerceAtLeast(0)
        val y1 = (cy + ry).coerceAtMost(h - 1)
        val cropW = x1 - x0 + 1
        val cropH = y1 - y0 + 1
        if (cropW < 6 || cropH < 6) return null

        // Sample background colors from top corners & center sky
        val bgSamples = intArrayOf(
            frame.getPixel(min(w - 1, w / 2), min(h - 1, 4)) and 0xFFFFFF,
            frame.getPixel(min(w - 1, 4), min(h - 1, 4)) and 0xFFFFFF,
            frame.getPixel(max(0, w - 5), min(h - 1, 4)) and 0xFFFFFF
        )

        val mask = BooleanArray(cropW * cropH)
        val rgbBuf = IntArray(cropW * cropH)
        val pixels = IntArray(cropW * cropH)
        frame.getPixels(pixels, 0, cropW, x0, y0, cropW, cropH)

        var totalMask = 0
        val ex = opponent?.let { (it.x*w).toInt() } ?: 0
        val ey = opponent?.let { (it.y*h).toInt() } ?: 0
        for (y in 0 until cropH) {
            val rowOff = y * cropW
            for (x in 0 until cropW) {
                val idx = rowOff + x
                if (opponent != null) {
                    val px=x0+x; val py=y0+y
                    val own=(px-cx)*(px-cx)+(py-cy)*(py-cy)
                    val other=(px-ex)*(px-ex)+(py-ey)*(py-ey)
                    if (other <= own) continue
                }
                val c = pixels[idx] and 0xFFFFFF
                rgbBuf[idx] = c

                // Ignore sky/background
                var isBg = false
                for (bg in bgSamples) {
                    if (colorDiff(c, bg) <= 34) {
                        isBg = true
                        break
                    }
                }
                if (isBg) continue

                // Ignore stickman's own body color
                if (bodyColor != null && colorDiff(c, bodyColor) <= 46) continue

                val r = (c shr 16) and 255
                val g = (c shr 8) and 255
                val b = c and 255
                // Ignore pure black stickman outline / shadows
                if (maxOf(r, g, b) < 38) continue

                mask[idx] = true
                totalMask++
            }
        }

        if (totalMask < 14) return null

        // Keep the largest connected component (the actual held weapon) to reject stray stage particles
        val activeIndices = extractLargestComponent(mask, cropW, cropH,cx-x0,cy-y0)
        if (activeIndices.size < 12) return null

        val queryFeat = buildFeatureFromPixels(activeIndices, cropW, rgbBuf) ?: return null

        val scored = ArrayList<Pair<WeaponSignature, Float>>(sigs.size)
        for (sig in sigs) {
            val score = similarity(queryFeat, sig.feature)
            scored.add(sig to score)
        }
        scored.sortByDescending { it.second }

        val best = scored.firstOrNull() ?: return null
        if (best.second < 0.60f || best.second - (scored.getOrNull(1)?.second ?: 0f) < .012f) return null

        val top3 = scored.take(3).map { it.first.weapon to it.second }
        return WeaponMatch(
            weapon = best.first.weapon,
            confidence = best.second,
            shapeClass = queryFeat.shapeClass,
            topCandidates = top3
        )
    }

    private fun extractLargestComponent(mask: BooleanArray, w: Int, h: Int, x: Int, y: Int): IntArray {
        val visited = BooleanArray(mask.size)
        val queue = IntArray(mask.size)
        var bestCluster = IntArray(0)
        var bestWeight = 0f

        for (start in mask.indices) {
            if (!mask[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true

            while (head < tail) {
                val cur = queue[head++]
                val cx = cur % w
                val cy = cur / w
                // 4-connected neighbors
                if (cx > 0 && mask[cur - 1] && !visited[cur - 1]) {
                    visited[cur - 1] = true
                    queue[tail++] = cur - 1
                }
                if (cx + 1 < w && mask[cur + 1] && !visited[cur + 1]) {
                    visited[cur + 1] = true
                    queue[tail++] = cur + 1
                }
                if (cy > 0 && mask[cur - w] && !visited[cur - w]) {
                    visited[cur - w] = true
                    queue[tail++] = cur - w
                }
                if (cy + 1 < h && mask[cur + w] && !visited[cur + w]) {
                    visited[cur + w] = true
                    queue[tail++] = cur + w
                }
            }
            if(tail < 12 || tail > mask.size*.38f) continue
            var nearest = Int.MAX_VALUE
            for (k in 0 until tail) {
                val dx=queue[k]%w-x; val dy=queue[k]/w-y
                nearest=minOf(nearest,dx*dx+dy*dy)
            }
            val weight=sqrt(tail.toFloat())/(1f+nearest/(.015f*w*h))
            if (weight > bestWeight) {
                bestWeight=weight
                bestCluster = queue.copyOf(tail)
            }
        }
        return bestCluster
    }

    private fun extractIconFeature(bmp: Bitmap): WeaponFeature? {
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)

        val rgbBuf = IntArray(w * h)
        val indices = ArrayList<Int>(w * h / 3)
        for (i in pixels.indices) {
            val argb = pixels[i]
            val alpha = (argb ushr 24) and 255
            if (alpha < 80) continue
            val c = argb and 0xFFFFFF
            val r = (c shr 16) and 255
            val g = (c shr 8) and 255
            val b = c and 255
            if (maxOf(r, g, b) < 28) continue
            rgbBuf[i] = c
            indices.add(i)
        }
        if (indices.size < 8) return null
        val arr = IntArray(indices.size) { indices[it] }
        return buildFeatureFromPixels(arr, w, rgbBuf)
    }

    private fun buildFeatureFromPixels(indices: IntArray, w: Int, rgbBuf: IntArray): WeaponFeature? {
        val n = indices.size
        if (n < 8) return null

        val bins = FloatArray(24)
        var sumX = 0.0
        var sumY = 0.0
        var satSum = 0f
        var neonCount = 0
        var darkCount = 0
        val hsv = FloatArray(3)

        for (idx in indices) {
            val x = idx % w
            val y = idx / w
            sumX += x
            sumY += y

            val c = rgbBuf[idx]
            val r = (c shr 16) and 255
            val g = (c shr 8) and 255
            val b = c and 255
            AndroidColor.RGBToHSV(r, g, b, hsv)
            val hue = hsv[0]
            val sat = hsv[1]
            val value = hsv[2]
            satSum += sat
            if (sat > 0.62f && value > 0.60f) neonCount++
            if (value < 0.34f) darkCount++

            if (sat < 0.20f) {
                val nBin = when {
                    value < 0.25f -> 18
                    value < 0.42f -> 19
                    value < 0.58f -> 20
                    value < 0.74f -> 21
                    value < 0.88f -> 22
                    else -> 23
                }
                bins[nBin] += 1f
            } else {
                val hBin = ((hue / 20f).toInt()).coerceIn(0, 17)
                bins[hBin] += 1f
            }
        }
        normalize(bins)

        // Rotation-invariant PCA shape descriptors
        val mx = sumX / n
        val my = sumY / n
        var cxx = 0.0
        var cyy = 0.0
        var cxy = 0.0
        for (idx in indices) {
            val dx = (idx % w) - mx
            val dy = (idx / w) - my
            cxx += dx * dx
            cyy += dy * dy
            cxy += dx * dy
        }
        cxx /= n
        cyy /= n
        cxy /= n

        val trace = cxx + cyy
        val det = cxx * cyy - cxy * cxy
        val disc = sqrt(max(0.0, trace * trace * 0.25 - det))
        val l1 = max(0.01, trace * 0.5 + disc)
        val l2 = max(0.01, trace * 0.5 - disc)
        val elongation = sqrt(l1 / l2).toFloat().coerceIn(1f, 20f)
        val compactness = (n / (4.0 * PI * sqrt(l1 * l2))).toFloat().coerceIn(0.15f, 1.3f)

        val shapeClass = when {
            elongation >= 4.2f -> "장검·창형"
            elongation >= 1.9f -> "중형·원거리형"
            compactness >= 0.78f -> "구체·방패형"
            else -> "특수·곡선형"
        }

        return WeaponFeature(
            bins = bins,
            elongation = elongation,
            compactness = compactness,
            meanSat = satSum / n,
            neonRatio = neonCount.toFloat() / n,
            darkRatio = darkCount.toFloat() / n,
            shapeClass = shapeClass
        )
    }

    private fun similarity(a: WeaponFeature, b: WeaponFeature): Float {
        val colorSim = cosine(a.bins, b.bins).coerceIn(0f, 1f)
        val elongDiff = abs(ln(a.elongation.toDouble()) - ln(b.elongation.toDouble())).toFloat()
        val elongSim = exp(-elongDiff * 0.85f)
        val compSim = (1f - abs(a.compactness - b.compactness) * 1.4f).coerceIn(0f, 1f)
        val chromaDiff = (abs(a.meanSat - b.meanSat) + abs(a.neonRatio - b.neonRatio) + abs(a.darkRatio - b.darkRatio)) / 3f
        val chromaSim = (1f - chromaDiff * 1.6f).coerceIn(0f, 1f)

        return (colorSim * 0.50f + elongSim * 0.25f + compSim * 0.10f + chromaSim * 0.15f).coerceIn(0f, 1f)
    }

    private fun normalize(v: FloatArray) {
        var sumSq = 0f
        for (x in v) sumSq += x * x
        val norm = sqrt(sumSq)
        if (norm > 0f) for (i in v.indices) v[i] /= norm
    }

    private fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }

    private fun colorDiff(a: Int, b: Int): Int {
        val dr = abs(((a shr 16) and 255) - ((b shr 16) and 255))
        val dg = abs(((a shr 8) and 255) - ((b shr 8) and 255))
        val db = abs((a and 255) - (b and 255))
        return maxOf(dr, dg, db)
    }
}
