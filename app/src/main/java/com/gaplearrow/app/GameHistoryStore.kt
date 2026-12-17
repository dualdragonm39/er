package com.gaplearrow.app

import android.content.Context
import org.json.JSONArray

class GameHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("gaplearrow_history_v04", Context.MODE_PRIVATE)

    @Synchronized fun append(state: GameState) {
        val old = runCatching { JSONArray(prefs.getString(KEY, "[]")) }.getOrElse { JSONArray() }
        old.put(state.toJson())
        while (old.length() > 500) old.remove(0)
        prefs.edit().putString(KEY, old.toString()).putInt(KEY_COUNT, old.length()).apply()
    }

    fun exportJson(): String = prefs.getString(KEY, "[]") ?: "[]"

    /** Cached counter: avoids re-parsing up to 500 snapshots on every status refresh. */
    @Synchronized fun count(): Int {
        if (prefs.contains(KEY_COUNT)) return prefs.getInt(KEY_COUNT, 0)
        val n = runCatching { JSONArray(exportJson()).length() }.getOrDefault(0)
        prefs.edit().putInt(KEY_COUNT, n).apply()
        return n
    }

    companion object {
        private const val KEY = "games"
        private const val KEY_COUNT = "games_count"
    }
}
