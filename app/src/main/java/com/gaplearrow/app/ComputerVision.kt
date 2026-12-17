package com.gaplearrow.app

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class DetectedTile(val tile: DominoTile, val bounds: Rect, val confidence: Float)
data class VisionResult(
    val handTiles: List<DetectedTile> = emptyList(),
    val tableTiles: List<DetectedTile> = emptyList(),
    val detectedPips: List<Int> = emptyList(),
    val note: String = "No calibrated Higgs Domino Island layout"
)

/**
 * CV module boundary. Heuristic pip-blob counter inside caller-supplied tile regions.
 *
 * v0.5.1 changes:
 * - Pip polarity is detected automatically (dark pips on light tile, or light pips on dark tile).
 * - The tile is split along its long axis (vertical tiles -> top/bottom, horizontal -> left/right).
 * - A margin is trimmed so tile borders and the divider line are not counted as pips.
 * - Confidence is derived from blob size consistency instead of a constant.
 */
class DominoVision {
    fun inspect(bitmap: Bitmap, handRegions: List<Rect> = emptyList(), tableRegions: List<Rect> = emptyList()): VisionResult {
        val hand = handRegions.mapNotNull { detectTile(bitmap, it) }
        val table = tableRegions.mapNotNull { detectTile(bitmap, it) }
        return VisionResult(
            hand, table, (hand + table).flatMap { listOf(it.tile.a, it.tile.b) },
            if (hand.isEmpty() && table.isEmpty()) "Belum ada ROI kartu terkalibrasi; OCR saja tidak mengenali titik domino."
            else "Deteksi pip pada ROI selesai; verifikasi hasil sebelum disimpan."
        )
    }

    fun detectTile(bitmap: Bitmap, region: Rect): DetectedTile? {
        val r = Rect(region)
        if (!r.intersect(0, 0, bitmap.width, bitmap.height)) return null
        if (r.width() < 12 || r.height() < 12) return null
        val halfA: Rect
        val halfB: Rect
        if (r.height() > r.width()) {
            val mid = r.top + r.height() / 2
            halfA = Rect(r.left, r.top, r.right, mid)
            halfB = Rect(r.left, mid, r.right, r.bottom)
        } else {
            val mid = r.left + r.width() / 2
            halfA = Rect(r.left, r.top, mid, r.bottom)
            halfB = Rect(mid, r.top, r.right, r.bottom)
        }
        val a = analyzeHalf(bitmap, halfA) ?: return null
        val b = analyzeHalf(bitmap, halfB) ?: return null
        val confidence = ((a.quality + b.quality) / 2f).coerceIn(0.1f, 0.85f)
        return DetectedTile(DominoTile(a.count, b.count), r, confidence)
    }

    private class HalfResult(val count: Int, val quality: Float)

    private fun luminance(c: Int): Int {
        val red = (c shr 16) and 255
        val green = (c shr 8) and 255
        val blue = c and 255
        return (red * 299 + green * 587 + blue * 114) / 1000
    }

    private fun analyzeHalf(b: Bitmap, outer: Rect): HalfResult? {
        val mx = (outer.width() * 0.08f).toInt()
        val my = (outer.height() * 0.08f).toInt()
        val left = outer.left + mx
        val top = outer.top + my
        val width = outer.width() - 2 * mx
        val height = outer.height() - 2 * my
        if (width < 5 || height < 5) return null

        val pixels = IntArray(width * height)
        b.getPixels(pixels, 0, width, left, top, width, height)
        val lum = IntArray(pixels.size) { luminance(pixels[it]) }

        // Background level = median luminance. Pips are the pixels that deviate strongly from it.
        val hist = IntArray(256)
        for (v in lum) hist[v]++
        var acc = 0
        var median = 0
        for (i in 0..255) {
            acc += hist[i]
            if (acc >= lum.size / 2) { median = i; break }
        }
        val darkPips = median >= 128
        val delta = 60
        val mask = BooleanArray(lum.size) { if (darkPips) lum[it] < median - delta else lum[it] > median + delta }

        val total = width * height
        val minArea = max(3, (total * 0.003f).toInt())
        val maxArea = max(minArea + 1, (total * 0.12f).toInt())
        val visited = BooleanArray(total)
        val queue = IntArray(total)
        val areas = ArrayList<Int>()
        var rejected = 0

        for (i in 0 until total) {
            if (visited[i] || !mask[i]) continue
            var head = 0
            var tail = 0
            queue[tail++] = i
            visited[i] = true
            var area = 0
            var minX = width; var maxX = 0; var minY = height; var maxY = 0
            while (head < tail) {
                val p = queue[head++]
                val x = p % width
                val y = p / width
                area++
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                if (x > 0) { val n = p - 1; if (!visited[n] && mask[n]) { visited[n] = true; queue[tail++] = n } }
                if (x + 1 < width) { val n = p + 1; if (!visited[n] && mask[n]) { visited[n] = true; queue[tail++] = n } }
                if (y > 0) { val n = p - width; if (!visited[n] && mask[n]) { visited[n] = true; queue[tail++] = n } }
                if (y + 1 < height) { val n = p + width; if (!visited[n] && mask[n]) { visited[n] = true; queue[tail++] = n } }
            }
            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            val aspect = max(bw, bh).toFloat() / min(bw, bh).toFloat()
            val fill = area.toFloat() / (bw * bh).toFloat()
            // A pip is roughly round: bounded area, near-square box, and a filled box (circle ~0.78).
            if (area in minArea..maxArea && aspect < 2.0f && fill > 0.5f) areas.add(area) else if (area >= minArea) rejected++
        }

        if (areas.size > 6) return null
        // Blank half (count 0) cannot be told apart from a failed/misplaced ROI: keep confidence low.
        if (areas.isEmpty()) return HalfResult(0, if (rejected == 0) 0.7f else 0.2f)
        val mean = areas.average().toFloat()
        val variance = areas.map { (it - mean) * (it - mean) }.average().toFloat()
        val cv = sqrt(variance) / mean
        val quality = (0.85f - cv - rejected * 0.15f).coerceIn(0.1f, 0.85f)
        return HalfResult(areas.size, quality)
    }
}
