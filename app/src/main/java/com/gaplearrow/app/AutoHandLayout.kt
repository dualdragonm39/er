package com.gaplearrow.app

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.max

/**
 * Screen-layout locator tuned against supplied Higgs Domino Island landscape captures.
 *
 * Finds the bright vertical faces of the player's domino tiles in the lower hand band.
 * It supports 1..7 visible tiles; it does not assume seven equal-width slots across
 * the entire screen. This is a geometric locator only: DominoVision must still read
 * both pip halves and the user should verify uncertain reads.
 */
class AutoHandLayout {
    fun locate(bitmap: Bitmap): List<Rect> {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 320 || h < 180) return emptyList()

        // In the supplied 16:9 landscape captures, the player's hand occupies
        // approximately y=0.69..0.92. The cards are centered and have bright faces.
        val y0 = (h * 0.685f).toInt().coerceIn(0, h - 1)
        val y1 = (h * 0.925f).toInt().coerceIn(y0 + 1, h)
        val profile = FloatArray(w)
        for (x in 0 until w) {
            var bright = 0
            val stride = max(1, (y1 - y0) / 48)
            var samples = 0
            var y = y0
            while (y < y1) {
                val c = bitmap.getPixel(x, y)
                val r = (c shr 16) and 255
                val g = (c shr 8) and 255
                val b = c and 255
                val lum = (r * 299 + g * 587 + b * 114) / 1000
                if (lum > 160 && minOf(r, g, b) > 105) bright++
                samples++
                y += stride
            }
            profile[x] = if (samples == 0) 0f else bright.toFloat() / samples
        }

        // A card face stays bright through much of its vertical height. Avatars,
        // labels and isolated UI highlights generally fail the minimum width test.
        val active = BooleanArray(w) { profile[it] >= 0.28f }
        val raw = ArrayList<Pair<Int, Int>>()
        var start = -1
        for (x in 0..w) {
            val on = x < w && active[x]
            if (on && start < 0) start = x
            if (!on && start >= 0) {
                val end = x
                val width = end - start
                if (width >= w * 0.035f && width <= w * 0.085f) {
                    raw += start to end
                }
                start = -1
            }
        }
        if (raw.isEmpty()) return emptyList()

        // Merge tiny interruptions caused by pips/shadows, but not the visible gaps
        // between neighboring cards.
        val merged = ArrayList<Pair<Int, Int>>()
        for (run in raw) {
            val last = merged.lastOrNull()
            if (last != null && run.first - last.second <= w * 0.004f) {
                merged[merged.lastIndex] = last.first to run.second
            } else merged += run
        }

        // More than seven candidates usually means a false positive from the UI.
        // Keep the seven strongest face-width candidates rather than inventing slots.
        val chosen = if (merged.size > 7) {
            merged.sortedByDescending { it.second - it.first }.take(7).sortedBy { it.first }
        } else merged

        val top = (h * 0.685f).toInt()
        val bottom = (h * 0.925f).toInt()
        val pad = (w * 0.002f).toInt()
        return chosen.map { (left, right) ->
            Rect(
                (left - pad).coerceAtLeast(0),
                top.coerceAtLeast(0),
                (right + pad).coerceAtMost(w),
                bottom.coerceAtMost(h)
            )
        }
    }
}
