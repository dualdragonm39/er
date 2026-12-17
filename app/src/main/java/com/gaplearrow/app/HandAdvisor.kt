package com.gaplearrow.app

/** Saran hitungan sederhana dari kartu sendiri. Bukan model AI dan tidak menjamin menang. */
object HandAdvisor {
    data class Move(val index: Int, val tile: DominoTile, val end: Int, val score: Float, val reason: String)

    fun rank(hand: List<DominoTile>, left: Int, right: Int, opponentCounts: IntArray?): List<Move> {
        val ends = if (left == right) listOf(left) else listOf(left, right)
        return hand.flatMapIndexed { index, tile ->
            ends.mapNotNull { end ->
                val newEnd = tile.other(end) ?: return@mapNotNull null
                val otherEnd = if (end == left) right else left
                // Berapa kartu sisa di tangan yang masih bisa jalan setelah langkah ini.
                val follow = hand.filterIndexed { i, t -> i != index && (t.matches(newEnd) || t.matches(otherEnd)) }.size
                val opp = opponentCounts?.get(newEnd)
                val score = 3f * follow - (opp ?: 0) + (if (tile.a == tile.b) 2f else 0f) + (tile.a + tile.b) / 12f
                Move(index, tile, end, score, "sisa $follow kartu bisa jalan" + (opp?.let { ", lawan punya $it angka $newEnd" } ?: ""))
            }
        }.sortedByDescending { it.score }
    }

    fun advise(hand: List<DominoTile>, left: Int, right: Int, opponentCounts: IntArray?): String {
        val moves = rank(hand, left, right, opponentCounts)
        if (moves.isEmpty()) return "Tidak ada kartu yang cocok dengan $left/$right: tidak bisa jalan."
        return moves.take(3).mapIndexed { i, m -> "${i + 1}. ${m.tile} di ujung ${m.end}: ${m.reason}" }.joinToString("\n")
    }
}
