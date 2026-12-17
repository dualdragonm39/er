package com.gaplearrow.app

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.nio.FloatBuffer

/**
 * Satu-satunya pintu akses file model: impor dari HP, validasi, simpan, hapus.
 * Model impor diprioritaskan; assets/models/ menjadi cadangan.
 * Kontrak v2 (notebook Colab bagian 9): input obs [1,188] + h [1,G]; output logits [1,57], value, belief, h_out [1,G].
 */
class ModelStore(context: Context) {
    companion object {
        private const val ASSET_PATH = "models/gaple_policy.onnx"
        private const val MAX_BYTES = 50L * 1024 * 1024
        @Volatile private var assetPresent: Boolean? = null
    }

    private val app = context.applicationContext
    private val dir = File(app.filesDir, "models").apply { mkdirs() }
    private val file = File(dir, "gaple_policy.onnx")
    private val prefs = app.getSharedPreferences("model_store", Context.MODE_PRIVATE)

    private fun hasAsset(): Boolean {
        assetPresent?.let { return it }
        val ok = runCatching { app.assets.open(ASSET_PATH).close() }.isSuccess
        assetPresent = ok
        return ok
    }

    /** Berubah setiap model diganti/dihapus, dipakai service untuk memuat ulang. */
    fun stamp(): String = if (file.exists()) "${file.lastModified()}:${file.length()}" else "asset"

    fun loadBytes(): ByteArray? = runCatching {
        if (file.exists()) file.readBytes() else app.assets.open(ASSET_PATH).use { it.readBytes() }
    }.getOrNull()

    fun status(): String = when {
        file.exists() -> "Model aktif: ${prefs.getString("name", file.name)} (${file.length() / 1024} KB)" +
            (prefs.getString("info", null)?.let { "\n$it" } ?: "")
        hasAsset() -> "Model aktif: bawaan APK"
        else -> "Belum ada model. Impor file .onnx hasil Colab (notebook v2, bagian 9)."
    }

    fun hasImported() = file.exists()

    fun isAvailable() = file.exists() || hasAsset()

    fun delete() {
        file.delete()
        prefs.edit().clear().apply()
    }

    /** Blocking: panggil dari background thread. Model lama tetap dipakai bila gagal. */
    fun import(uri: Uri): String {
        val name = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "model.onnx"
        require(name.endsWith(".onnx", ignoreCase = true)) { "File harus berekstensi .onnx" }
        val temp = File.createTempFile("import", ".tmp", dir)
        try {
            val input = requireNotNull(app.contentResolver.openInputStream(uri)) { "File tidak bisa dibuka" }
            input.use { source ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = source.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= MAX_BYTES) { "Ukuran model melebihi 50 MB" }
                        out.write(buffer, 0, n)
                    }
                }
            }
            val info = validate(temp.readBytes())
            check(temp.renameTo(file)) { "Gagal menyimpan model" }
            prefs.edit().putString("name", name).putString("info", info).apply()
            return name
        } finally {
            temp.delete()
        }
    }

    /** Memeriksa kontrak v2 dengan satu inferensi nol. Mengembalikan ringkasan model. */
    private fun validate(bytes: ByteArray): String {
        val env = OrtEnvironment.getEnvironment()
        val session = runCatching { env.createSession(bytes) }.getOrElse {
            throw IllegalArgumentException("Bukan model ONNX yang utuh (bobot harus menyatu dalam satu file)")
        }
        session.use { s ->
            if ("features" in s.inputNames) {
                throw IllegalArgumentException("Model lama (kontrak v1: [1,32]→[1,14]) tidak didukung lagi. Export ulang dari notebook v2, bagian 9.")
            }
            require(s.inputNames.toSet() == setOf("obs", "h")) { "Input harus 'obs' dan 'h' (export dari notebook v2, bagian 9)" }
            val obsInfo = s.inputInfo["obs"]?.info as? TensorInfo
            require(obsInfo != null && obsInfo.type == OnnxJavaType.FLOAT && obsInfo.shape.size == 2 &&
                obsInfo.shape[1] == Rl.OBS_DIM.toLong()) { "Input obs harus float [1,${Rl.OBS_DIM}]" }
            val hInfo = s.inputInfo["h"]?.info as? TensorInfo
            require(hInfo != null && hInfo.type == OnnxJavaType.FLOAT && hInfo.shape.size == 2 && hInfo.shape[1] > 0) {
                "Input h harus float [1,ukuran GRU]"
            }
            val gru = hInfo.shape[1].toInt()
            val names = s.outputNames.toList()
            require(names.containsAll(listOf("logits", "value", "h_out"))) { "Output harus memuat logits, value, h_out" }
            OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(Rl.OBS_DIM)), longArrayOf(1, Rl.OBS_DIM.toLong())).use { t1 ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(gru)), longArrayOf(1, gru.toLong())).use { t2 ->
                    s.run(mapOf("obs" to t1, "h" to t2)).use { r ->
                        fun out(n: String): FloatArray {
                            val fb = (r[names.indexOf(n)] as OnnxTensor).floatBuffer
                            return FloatArray(fb.remaining()).also { fb.get(it) }
                        }
                        val logits = out("logits")
                        val hOut = out("h_out")
                        require(logits.size == Rl.N_ACT && logits.all { it.isFinite() }) { "Output logits harus float [1,${Rl.N_ACT}]" }
                        require(hOut.size == gru && hOut.all { it.isFinite() }) { "Output h_out harus float [1,$gru]" }
                    }
                }
            }
            val meta = runCatching { s.metadata.customMetadata }.getOrNull().orEmpty()
            val iter = meta["iteration"]?.let { " • iterasi $it" } ?: ""
            return "Kontrak RL v2 • GRU $gru$iter"
        }
    }
}
