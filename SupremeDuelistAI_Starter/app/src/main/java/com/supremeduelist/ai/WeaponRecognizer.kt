package com.supremeduelist.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class WeaponMatch(
    val weapon: WeaponEntry,
    val confidence: Float
)

private data class WeaponSignature(
    val weapon: WeaponEntry,
    val bins: FloatArray // 12 hue bins + 3 neutral bins (dark, mid, bright) = 15 dims
)

object WeaponRecognizer {
    @Volatile
    private var signatures: List<WeaponSignature>? = null

    fun loadIcon(context: Context, weaponId: Int): Bitmap? = runCatching {
        context.assets.open("weapons/$weaponId.png").use { BitmapFactory.decodeStream(it) }
    }.getOrNull()

    private fun ensureSignatures(context: Context): List<WeaponSignature> {
        signatures?.let { return it }
        val weapons = WeaponRepository.load(context)
        val built = weapons.mapNotNull { w ->
            val bmp = loadIcon(context, w.id) ?: return@mapNotNull null
            val sig = extractIconSignature(bmp)
            bmp.recycle()
            if (sig != null) WeaponSignature(w, sig) else null
        }
        signatures = built
        return built
    }

    /**
     * Crops a neighborhood around the detected stickman, ignores background and the
     * stickman's own body color, and compares remaining weapon/effect pixels against
     * the 66 real weapon icon signatures.
     */
    fun identifyNearCharacter(
        context: Context,
        frame: Bitmap,
        point: CharacterPoint?,
        bodyColor: Int?
    ): WeaponMatch? {
        if (point == null) return null
        val sigs = ensureSignatures(context)
        if (sigs.isEmpty()) return null

        val w = frame.width
        val h = frame.height
        val cx = (point.x * w).toInt().coerceIn(0, w - 1)
        val cy = (point.y * h).toInt().coerceIn(0, h - 1)
        val rx = max(14, (w * 0.11f).toInt())
        val ry = max(16, (h * 0.14f).toInt())
        val x0 = (cx - rx).coerceAtLeast(0)
        val x1 = (cx + rx).coerceAtMost(w - 1)
        val y0 = (cy - ry).coerceAtLeast(0)
        val y1 = (cy + ry).coerceAtMost(h - 1)

        // Estimate dominant sky/background color from top corners of the frame
        val bgColor = frame.getPixel(min(w - 1, w / 2), min(h - 1, 4)) and 0xFFFFFF
        val bins = FloatArray(15)
        var nonBodyCount = 0

        for (y in y0..y1) {
            for (x in x0..x1) {
                val c = frame.getPixel(x, y) and 0xFFFFFF
                if (colorDiff(c, bgColor) <= 38) continue
                if (bodyColor != null && colorDiff(c, bodyColor) <= 44) continue
                val r = (c shr 16) and 255
                val g = (c shr 8) and 255
                val b = c and 255
                // Skip pure stickman black outline
                if (maxOf(r, g, b) < 42) continue
                addColorToBins(r, g, b, bins)
                nonBodyCount++
            }
        }

        if (nonBodyCount < 18) return null
        normalize(bins)

        var best: WeaponSignature? = null
        var bestScore = -1f
        for (sig in sigs) {
            val sim = cosine(bins, sig.bins)
            if (sim > bestScore) {
                bestScore = sim
                best = sig
            }
        }

        val winner = best ?: return null
        return if (bestScore >= 0.42f) WeaponMatch(winner.weapon, bestScore) else null
    }

    private fun extractIconSignature(bmp: Bitmap): FloatArray? {
        val bins = FloatArray(15)
        var count = 0
        for (y in 0 until bmp.height) {
            for (x in 0 until bmp.width) {
                val argb = bmp.getPixel(x, y)
                val alpha = (argb ushr 24) and 255
                if (alpha < 80) continue
                val r = (argb shr 16) and 255
                val g = (argb shr 8) and 255
                val b = argb and 255
                if (maxOf(r, g, b) < 30) continue
                addColorToBins(r, g, b, bins)
                count++
            }
        }
        if (count < 8) return null
        normalize(bins)
        return bins
    }

    private fun addColorToBins(r: Int, g: Int, b: Int, bins: FloatArray) {
        val hsv = FloatArray(3)
        AndroidColor.RGBToHSV(r, g, b, hsv)
        val hue = hsv[0]
        val sat = hsv[1]
        val value = hsv[2]
        if (sat < 0.22f) {
            val idx = when {
                value < 0.42f -> 12
                value < 0.72f -> 13
                else -> 14
            }
            bins[idx] += 1f
        } else {
            val hBin = ((hue / 30f).toInt()).coerceIn(0, 11)
            bins[hBin] += 1f
        }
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
