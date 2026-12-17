package com.gaplearrow.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import java.nio.FloatBuffer
import kotlin.math.exp

/** Satu aksi legal beserta peluangnya (softmax atas aksi legal, sama dengan cara agen bermain di Colab). */
class RlMove(val action: Int, val prob: Float) {
    val card: Int get() = action / 2
    /** 0 = ujung "kiri" (angka lebih kecil dari pasangan ujung), 1 = ujung "kanan". */
    val side: Int get() = action % 2
}

class RlResult(
    val moves: List<RlMove>,
    val mustPass: Boolean,
    /** Perkiraan nilai posisi dari model (skala reward -1/3..1); hanya untuk diagnosa. */
    val value: Float,
    /** Memori GRU baru; dipakai bila gerakan ini benar-benar dimainkan. */
    val hiddenOut: FloatArray
)

/**
 * Menjalankan model RL v2 (PPO + GRU + belief) hasil notebook Colab, satu langkah per panggilan.
 * Kontrak ONNX: input obs [1,188], h [1,G]; output logits [1,57], value [1,1], belief [1,28,3], h_out [1,G].
 */
class RlPolicyEngine(context: Context) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession? = runCatching {
        ModelStore(context).loadBytes()?.let { env.createSession(it) }
    }.getOrNull()
    private val outNames: List<String> = session?.outputNames?.toList() ?: emptyList()

    val gruSize: Int = runCatching {
        ((session!!.inputInfo["h"]!!.info as TensorInfo).shape[1]).toInt()
    }.getOrDefault(0)

    /** null = siap dipakai; selain itu alasan model tak bisa dipakai. */
    val problem: String? = when {
        session == null -> "Model belum ada / gagal dimuat"
        session.inputNames.toSet() != setOf("obs", "h") ||
            !outNames.containsAll(listOf("logits", "value", "h_out")) ->
            "Model bukan kontrak RL v2 (export ulang dari notebook bagian 9)"
        gruSize <= 0 -> "Ukuran memori GRU tidak terbaca"
        else -> null
    }

    val ready: Boolean get() = problem == null

    private fun floats(res: OrtSession.Result, name: String): FloatArray {
        val t = res[outNames.indexOf(name)] as OnnxTensor
        val fb = t.floatBuffer
        return FloatArray(fb.remaining()).also { fb.get(it) }
    }

    fun evaluate(obs: FloatArray, legal: BooleanArray, hidden: FloatArray?): RlResult? {
        val s = session ?: return null
        if (!ready || obs.size != Rl.OBS_DIM || legal.size != Rl.N_ACT) return null
        val h = if (hidden != null && hidden.size == gruSize) hidden else FloatArray(gruSize)
        var tObs: OnnxTensor? = null
        var tH: OnnxTensor? = null
        try {
            tObs = OnnxTensor.createTensor(env, FloatBuffer.wrap(obs), longArrayOf(1, Rl.OBS_DIM.toLong()))
            tH = OnnxTensor.createTensor(env, FloatBuffer.wrap(h), longArrayOf(1, gruSize.toLong()))
            s.run(mapOf("obs" to tObs, "h" to tH)).use { res ->
                val logits = floats(res, "logits")
                val hOut = floats(res, "h_out")
                val value = floats(res, "value").firstOrNull() ?: 0f
                if (logits.size != Rl.N_ACT || hOut.size != gruSize || logits.any { !it.isFinite() }) return null
                val idx = (0 until Rl.N_ACT).filter { legal[it] }
                if (idx.isEmpty()) return null
                if (idx.size == 1 && idx[0] == Rl.PASS) return RlResult(emptyList(), true, value, hOut)
                val top = idx.maxOf { logits[it] }
                val exps = idx.map { exp((logits[it] - top).toDouble()) }
                val sum = exps.sum()
                val moves = idx.indices
                    .map { RlMove(idx[it], (exps[it] / sum).toFloat()) }
                    .sortedByDescending { it.prob }
                return RlResult(moves, false, value, hOut)
            }
        } finally {
            tObs?.close()
            tH?.close()
        }
    }

    override fun close() { session?.close() }
}
