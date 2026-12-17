package com.gaplearrow.app

/** Checks move legality only. It does not rank, select, or recommend a move. */
object LegalMoveValidator {
    fun legalSides(tile: DominoTile, leftEnd: Int, rightEnd: Int): List<BoardSide> {
        require(leftEnd in 0..6 && rightEnd in 0..6)
        val result = mutableListOf<BoardSide>()
        if (tile.matches(leftEnd)) result += BoardSide.LEFT
        if (tile.matches(rightEnd) && (rightEnd != leftEnd || BoardSide.RIGHT !in result)) {
            result += BoardSide.RIGHT
        }
        return result
    }
}
