package com.gaplearrow.app

/**
 * Kontrak antara APK dan model RL v2 dari notebook Colab (kelas `Gaple` di notebook).
 * Semua indeks di sini HARUS sama persis dengan notebook; ubah keduanya bersamaan.
 *
 * Kartu: 28 kartu unik, diurut (0|0, 0|1, ... 0|6, 1|1, ... 6|6).
 * Aksi : kartu*2 + sisi (0 = ujung "kiri", 1 = ujung "kanan"), 56 = pass.
 * Obs  : 188 angka, susunan di [buildObs].
 */
object Rl {
    const val N_NUM = 7
    const val N_CARDS = 28
    const val N_ACT = 57
    const val PASS = 56
    const val OBS_DIM = 188

    /** Nilai "aksi terakhir" di blok lawan untuk pass (kartu bernilai 0..27). */
    const val LAST_PASS = 28

    private val cardA = IntArray(N_CARDS)
    private val cardB = IntArray(N_CARDS)
    private val index = Array(N_NUM) { IntArray(N_NUM) }

    init {
        var i = 0
        for (a in 0 until N_NUM) {
            for (b in a until N_NUM) {
                cardA[i] = a
                cardB[i] = b
                index[a][b] = i
                index[b][a] = i
                i++
            }
        }
    }

    fun cardId(a: Int, b: Int): Int = index[a][b]
    fun cardId(t: DominoTile): Int = index[t.a][t.b]
    fun tile(id: Int): DominoTile = DominoTile(cardA[id], cardB[id])
    fun matches(id: Int, pip: Int): Boolean = cardA[id] == pip || cardB[id] == pip

    /**
     * Aksi legal persis seperti `Gaple.legal_mask()` di notebook.
     * left < 0 berarti papan kosong (semua kartu boleh dibuka). Bila tak ada yang cocok -> hanya PASS.
     */
    fun legalMask(hand: List<Int>, left: Int, right: Int): BooleanArray {
        val m = BooleanArray(N_ACT)
        if (left < 0) {
            for (c in hand) m[c * 2] = true
            return m
        }
        var any = false
        for (c in hand) {
            if (matches(c, left)) { m[c * 2] = true; any = true }
            if (left != right && matches(c, right)) { m[c * 2 + 1] = true; any = true }
        }
        if (!any) m[PASS] = true
        return m
    }

    /** Susunan sama dengan `Gaple.obs()`; sudut pandang pemain = kursi 0 (pengguna). */
    fun buildObs(s: TableSnapshot): FloatArray {
        val o = FloatArray(OBS_DIM)
        for (c in s.hand) o[c] = 1f                              // 0..27  kartu di tangan
        for (c in 0 until N_CARDS) if (s.played[c]) o[28 + c] = 1f // 28..55 kartu sudah keluar (termasuk milik sendiri)
        if (s.left >= 0) {
            o[56 + s.left] = 1f                                  // 56..62 ujung kiri
            o[63 + s.right] = 1f                                 // 63..69 ujung kanan
        }
        for (r in 0 until 3) {
            o[70 + r] = s.oppCount[r] / 7f                       // 70..72 jumlah kartu lawan 1..3 (urutan giliran)
            for (n in 0 until N_NUM) {                           // 80..100 angka yang pasti tak dimiliki lawan (pernah pass)
                if (((s.passedMask shr (r * 7 + n)) and 1L) != 0L) o[80 + r * 7 + n] = 1f
            }
            val la = s.lastAct[r]                                // 101..187 aksi terakhir lawan (29 slot per lawan)
            if (la >= 0) o[101 + r * 29 + la] = 1f
        }
        for (n in 0 until N_NUM) o[73 + n] = s.unseen[n] / 7f    // 73..79 angka di baris bawah layar game
        return o
    }
}
