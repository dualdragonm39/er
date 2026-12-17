package com.gaplearrow.app

class GameStateEngine {
    fun build(
        hand: List<DominoTile>,
        played: List<DominoTile>,
        leftEnd: Int?,
        rightEnd: Int?,
        players: List<PlayerState>,
        currentPlayerId: String?,
        tracker: OpponentTracker,
        confidence: Float
    ): GameState = GameState(
        hand=hand.toList(), playedTiles=played.toList(), leftEnd=leftEnd, rightEnd=rightEnd,
        players=players.toList(), currentPlayerId=currentPlayerId,
        passEvents=tracker.passHistory(),
        visibleDistribution=TileDistribution.from(hand + played),
        confidence=confidence.coerceIn(0f,1f)
    )
}
