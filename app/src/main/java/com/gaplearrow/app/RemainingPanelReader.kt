package com.gaplearrow.app

import android.graphics.Bitmap
import android.graphics.Color

/**
 * Baris bawah game: jumlah kartu per angka 0..6 yang masih dipegang lawan (bukan kartu sendiri).
 * Kartu ganda mengurangi 1 angka sebanyak satu; kartu biasa mengurangi 2 angka masing-masing satu.
 * Posisi relatif terhadap layar landscape, dikalibrasi dari rekaman 1066x480.
 */
object RemainingPanelReader {
    private const val FIRST_X = 0.3475f
    private const val STEP_X = 0.0536f
    private const val CENTER_Y = 0.969f
    private const val HALF_W = 0.010f
    private const val HALF_H = 0.022f

    /** Susun 7 angka menjadi satu gambar hitam-putih agar mudah dibaca OCR; ikon dadu dibuang. */
    fun prepare(frame: Bitmap): Bitmap? {
        if (frame.width <= frame.height) return null
        val w = (frame.width * HALF_W * 2).toInt()
        val h = (frame.height * HALF_H * 2).toInt()
        if (w < 4 || h < 4) return null
        val gap = w
        val outW = gap + 7 * (w + gap)
        val outH = h * 2
        val pixels = IntArray(outW * outH) { Color.WHITE }
        val cell = IntArray(w * h)
        for (i in 0 until 7) {
            val x = ((FIRST_X + STEP_X * i - HALF_W) * frame.width).toInt()
            val y = ((CENTER_Y - HALF_H) * frame.height).toInt().coerceAtMost(frame.height - h)
            frame.getPixels(cell, 0, w, x, y, w, h)
            for (p in cell.indices) {
                val c = cell[p]
                // Angka berwarna biru muda.
                if (Color.blue(c) > 170 && Color.green(c) > 120 && Color.red(c) < 140)
                    pixels[(p / w + h / 2) * outW + gap + i * (w + gap) + p % w] = Color.BLACK
            }
        }
        val small = Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
        val scale = (96f / outH).coerceAtLeast(1f)
        return Bitmap.createScaledBitmap(small, (outW * scale).toInt(), (outH * scale).toInt(), true)
    }

    /** Hanya diterima bila tepat 7 angka bernilai 0..7; selain itu dianggap tidak terbaca. */
    fun parse(text: String): IntArray? {
        val digits = text.filterNot { it.isWhitespace() }.map {
            when (it) { 'O', 'o' -> '0'; 'I', 'l', '|' -> '1'; else -> it }
        }
        if (digits.size != 7 || digits.any { it !in '0'..'7' }) return null
        return IntArray(7) { digits[it] - '0' }
    }
}
