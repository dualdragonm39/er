# GapleArrow v0.9.0 — Higgs Domino Island (Gaple)

Dibuat oleh **mier**.

Overlay yang membaca layar game, melacak jalannya ronde, dan menampilkan saran kartu dari model RL (PPO + GRU + belief) hasil notebook Colab. Tidak ada auto-tap: kamu yang menekan kartu.

## Alur pakai
1. Latih di Google Colab: `colab/gaple_rl_v2_colab.ipynb` → jalankan sampai **bagian 9 (Export ke APK)**. Sel itu menghasilkan `gaple_policy.onnx` dan menguji bahwa hasilnya sama dengan PyTorch.
2. Di HP: buka GapleArrow → **Impor model (.onnx)** → **Mulai**.
3. Buka game **saat ronde baru dibagikan** (7 kartu penuh, angka sisa lawan terbaca) supaya awal ronde terverifikasi. Memulai di tengah ronde tetap bisa, tetapi ujung meja perlu diisi sekali dan riwayat ditandai "tidak lengkap".

Arsip ini **tidak menyertakan model terlatih**; bobotnya ada di Colab milikmu.

## Kontrak model (harus sama dengan notebook)
- Input `obs` `[1,188]`, `h` `[1,G]` (memori GRU, mulai nol tiap ronde).
- Output `logits` `[1,57]`, `value`, `belief` `[1,28,3]`, `h_out` `[1,G]`.
- Aksi = kartu×2 + sisi, 56 = pass. Aksi ilegal disaring APK (`Rl.legalMask`, identik dengan `Gaple.legal_mask`).
- Susunan obs ada di `RlObs.kt`; ubah notebook dan APK bersamaan.

## Yang dibaca dari layar → input model
| Info | Sumber |
|---|---|
| Kartu di tangan (1–7) | CV titik kartu (heuristik) |
| Kartu yang sudah keluar | Selisih tangan sendiri + selisih angka sisa lawan |
| Angka sisa lawan (baris bawah) | OCR |
| Pass per lawan | OCR tulisan "LEWAT" + posisi, dan disimpulkan dari urutan giliran |
| Ujung meja | Dilacak dari kartu yang keluar (tidak membaca papan) |
| Kursi lawan yang main | Penunjuk giliran (arah giliran bisa dibalik di panel) |

## Batasan yang jujur
- **Belum pernah dibangun/dijalankan di HP oleh penulis perubahan ini.** Kompilasi Kotlin dan uji di perangkat tidak dilakukan di lingkungan penyusunan. Yang sudah diuji: rancangan pelacak + susunan obs terhadap environment `Gaple` notebook (observasi identik di 2406 keputusan pada pembacaan sempurna).
- Pembacaan kartu/OCR heuristik; salah baca menurunkan kualitas saran. Panel menampilkan keyakinan baca dan status "riwayat tidak lengkap".
- Bila lawan memainkan kartu yang persis sama dengan kedua ujung, sisi yang dipilih tak terlihat → aplikasi menampilkan dua pilihan ujung untuk diketuk (±10% keputusan).
- Dua langkah lawan dalam satu jeda pembacaan (±0,9 dtk) menandai riwayat tidak lengkap; ujung meja lalu perlu diisi.
- Arah giliran default kanan→atas→kiri (berlawanan jarum jam). Bila game kamu kebalikannya, ubah lewat tombol "Arah giliran" lalu Reset ronde. Asumsi ini belum diverifikasi pada game.
- Hanya jaringan yang berjalan di HP, tanpa ISMCTS.
- Dugaan arah/layout (landscape) dikalibrasi dari rekaman 1066×480; layar lain dapat menggeser deteksi kartu.

## Build
Android Studio, JDK 17, Android SDK 35, AGP 8.7.3, Kotlin 2.0.21, ONNX Runtime Android 1.20.0. `gradle-wrapper.jar` tidak disertakan; pakai Gradle dari Android Studio atau workflow `.github/workflows/build-apk.yml`.

Notebook versi lama (kontrak `[1,32]→[1,14]`) ada di `colab/legacy/` dan tidak lagi didukung.
