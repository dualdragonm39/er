package com.gaplearrow.app

import android.content.Context
import android.graphics.Rect

/** Normalized screen rectangles expressed as x,y,width,height percentages (0..100). */
data class NormalizedRoi(val x: Float, val y: Float, val width: Float, val height: Float) {
    init {
        require(x >= 0f && y >= 0f && width > 0f && height > 0f)
        require(x + width <= 100.01f && y + height <= 100.01f)
    }
    fun toRect(screenWidth: Int, screenHeight: Int): Rect {
        val left = (x / 100f * screenWidth).toInt().coerceIn(0, screenWidth - 1)
        val top = (y / 100f * screenHeight).toInt().coerceIn(0, screenHeight - 1)
        val right = ((x + width) / 100f * screenWidth).toInt().coerceIn(left + 1, screenWidth)
        val bottom = ((y + height) / 100f * screenHeight).toInt().coerceIn(top + 1, screenHeight)
        return Rect(left, top, right, bottom)
    }
    fun encode() = "$x,$y,$width,$height"
    companion object {
        fun parseMany(value: String): List<NormalizedRoi> = value.split(';')
            .map { it.trim() }.filter { it.isNotEmpty() }.map { token ->
                val p = token.split(',').map { it.trim().toFloat() }
                require(p.size == 4) { "Setiap ROI harus x,y,width,height" }
                NormalizedRoi(p[0], p[1], p[2], p[3])
            }
    }
}

class RoiCalibrationStore(context: Context) {
    private val prefs = context.getSharedPreferences("gaplearrow_roi_v05", Context.MODE_PRIVATE)
    fun saveHand(rois: List<NormalizedRoi>) {
        require(rois.size == 7) { "Harus tepat 7 ROI untuk kartu sendiri" }
        prefs.edit().putString(KEY_HAND, rois.joinToString(";") { it.encode() }).apply()
    }
    fun saveTable(rois: List<NormalizedRoi>) {
        prefs.edit().putString(KEY_TABLE, rois.joinToString(";") { it.encode() }).apply()
    }
    fun hand(): List<NormalizedRoi> = NormalizedRoi.parseMany(prefs.getString(KEY_HAND, "") ?: "")
    fun table(): List<NormalizedRoi> = NormalizedRoi.parseMany(prefs.getString(KEY_TABLE, "") ?: "")
    fun handRaw() = prefs.getString(KEY_HAND, "") ?: ""
    fun tableRaw() = prefs.getString(KEY_TABLE, "") ?: ""
    companion object { private const val KEY_HAND = "hand_rois"; private const val KEY_TABLE = "table_rois" }
}
