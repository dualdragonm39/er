package com.gaplearrow.app

import org.json.JSONArray
import org.json.JSONObject

data class DominoTile(val a: Int, val b: Int) {
    init { require(a in 0..6 && b in 0..6) }
    fun matches(pip: Int) = a == pip || b == pip
    fun other(pip: Int): Int? = when (pip) { a -> b; b -> a; else -> null }
    fun canonical() = if (a <= b) "$a-$b" else "$b-$a"
    override fun toString() = "[$a|$b]"
}

enum class BoardSide { LEFT, RIGHT }
enum class PlayerPosition { SELF, LEFT, TOP, RIGHT, UNKNOWN }

data class PlayerState(
    val playerId: String,
    val position: PlayerPosition,
    val remainingTiles: Int? = null
)

data class PassEvent(val playerId: String, val leftEnd: Int, val rightEnd: Int, val timestamp: Long)
data class PlayedEvent(val playerId: String, val tile: DominoTile, val side: BoardSide, val timestamp: Long)

data class GameState(
    val schemaVersion: Int = 1,
    val game: String = "HIGGS_DOMINO_ISLAND_GAPLE",
    val hand: List<DominoTile> = emptyList(),
    val playedTiles: List<DominoTile> = emptyList(),
    val leftEnd: Int? = null,
    val rightEnd: Int? = null,
    val players: List<PlayerState> = emptyList(),
    val currentPlayerId: String? = null,
    val passEvents: List<PassEvent> = emptyList(),
    val visibleDistribution: Map<Int, Int> = (0..6).associateWith { 0 },
    val confidence: Float = 0f,
    val capturedAt: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("schemaVersion", schemaVersion); put("game", game)
        put("hand", JSONArray(hand.map { JSONObject().put("a", it.a).put("b", it.b) }))
        put("playedTiles", JSONArray(playedTiles.map { JSONObject().put("a", it.a).put("b", it.b) }))
        put("leftEnd", leftEnd ?: JSONObject.NULL); put("rightEnd", rightEnd ?: JSONObject.NULL)
        put("players", JSONArray(players.map { p -> JSONObject().put("playerId",p.playerId).put("position",p.position.name).put("remainingTiles",p.remainingTiles ?: JSONObject.NULL) }))
        put("currentPlayerId", currentPlayerId ?: JSONObject.NULL)
        put("passEvents", JSONArray(passEvents.map { JSONObject().put("playerId",it.playerId).put("leftEnd",it.leftEnd).put("rightEnd",it.rightEnd).put("timestamp",it.timestamp) }))
        put("visibleDistribution", JSONObject().apply { (0..6).forEach { put(it.toString(), visibleDistribution[it] ?: 0) } })
        put("confidence", confidence.toDouble()); put("capturedAt", capturedAt)
    }
}

data class Recommendation(
    val action: String,
    val tileIndex: Int? = null,
    val side: String? = null,
    val confidence: Float = 0f,
    val modelVersion: String? = null,
    val metadata: Map<String, String> = emptyMap()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("schemaVersion", 1); put("action", action)
        put("tileIndex", tileIndex ?: JSONObject.NULL); put("side", side ?: JSONObject.NULL)
        put("confidence", confidence.toDouble()); put("modelVersion", modelVersion ?: JSONObject.NULL)
        put("metadata", JSONObject(metadata))
    }
}

/** Distribution counts tile appearances by value, not individual pips.
 * A 3-5 contributes one to 3 and one to 5; a double contributes once.
 */
object TileDistribution {
    fun from(tiles: Iterable<DominoTile>): Map<Int, Int> {
        val counts = (0..6).associateWith { 0 }.toMutableMap()
        tiles.forEach { tile ->
            counts[tile.a] = (counts[tile.a] ?: 0) + 1
            if (tile.b != tile.a) counts[tile.b] = (counts[tile.b] ?: 0) + 1
        }
        return counts
    }
}

class OpponentTracker {
    private val passes = mutableListOf<PassEvent>()
    private val plays = mutableListOf<PlayedEvent>()
    @Synchronized fun recordPass(playerId: String, leftEnd: Int, rightEnd: Int) {
        if (leftEnd !in 0..6 || rightEnd !in 0..6) return
        passes += PassEvent(playerId,leftEnd,rightEnd,System.currentTimeMillis())
    }
    @Synchronized fun reset() { passes.clear(); plays.clear() }
    @Synchronized fun recordPlayed(playerId: String,tile: DominoTile,side: BoardSide) {
        plays += PlayedEvent(playerId,tile,side,System.currentTimeMillis())
    }
    @Synchronized fun knownAbsentPips(playerId: String): Set<Int> =
        passes.filter { it.playerId == playerId }.flatMap { listOf(it.leftEnd,it.rightEnd) }.toSet()
    @Synchronized fun passCount(playerId: String) = passes.count { it.playerId == playerId }
    @Synchronized fun passHistory() = passes.toList()
    @Synchronized fun playHistory() = plays.toList()
    @Synchronized fun toJson(): String = JSONObject().apply {
        put("passes",JSONArray(passes.map { JSONObject().put("playerId",it.playerId).put("leftEnd",it.leftEnd).put("rightEnd",it.rightEnd).put("timestamp",it.timestamp) }))
        put("plays",JSONArray(plays.map { JSONObject().put("playerId",it.playerId).put("a",it.tile.a).put("b",it.tile.b).put("side",it.side.name).put("timestamp",it.timestamp) }))
    }.toString()
}
