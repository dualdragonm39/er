Opsional: letakkan gaple_policy.onnx hasil export notebook Colab v2 (bagian 9) di folder ini bila ingin model ikut di dalam APK.
Cara biasa: impor lewat tombol "Impor model (.onnx)" di aplikasi (lebih mudah, tanpa build ulang).
Kontrak: input obs [1,188] + h [1,G]; output logits [1,57], value, belief, h_out [1,G].
Model lama (kontrak v1: [1,32] -> [1,14]) tidak didukung lagi.
