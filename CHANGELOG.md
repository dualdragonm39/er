# Changelog

## 0.9.0
Integrasi model RL v2 (notebook `colab/gaple_rl_v2_colab.ipynb`, bagian 9) dan perbaikan menyeluruh.

**Model**
- Mesin inferensi baru `RlPolicyEngine`: obs 188 + memori GRU -> 57 aksi (PPO + GRU + belief). Kontrak v1 (`[1,32]->[1,14]`) dihapus.
- `ModelStore` memvalidasi kontrak v2 dengan satu inferensi uji dan menolak model lama dengan pesan jelas.
- Memori GRU dimajukan hanya saat gerakan pengguna benar-benar terdeteksi (sesuai cara training).

**Pelacak meja (`RoundTracker`, ditulis ulang)**
- Ujung meja dilacak otomatis dari kartu yang keluar; tidak perlu lagi diisi tiap langkah. Bila kartu lawan cocok di kedua ujung, ada dua kemungkinan: aplikasi menampilkan dua tombol pilihan.
- Kursi lawan, jumlah kartu lawan, aksi terakhir, dan pass per kursi dilacak lewat penunjuk giliran (arah giliran bisa dibalik di panel). Kursi yang dilompati disimpulkan pass.
- Kejadian dari CV tangan, OCR angka sisa, dan OCR "LEWAT" diurutkan menurut waktu pertama terlihat sebelum diproses.
- Saran tidak lagi mensyaratkan tepat 7 kartu; bisa dipakai di tengah ronde.
- Awal ronde diverifikasi (7 kartu + angka sisa = 7 per angka) sebelum papan dianggap kosong.

**Bug yang diperbaiki**
- Ronde baru yang terdeteksi otomatis membuat riwayat selalu "TIDAK LENGKAP" (tangan dikosongkan sebelum dibaca ulang).
- Ujung meja manual terhapus setiap kartu non-ganda keluar.
- Capture tidak mengikuti rotasi layar (portrait -> landscape game): ukuran capture dan panel kini menyesuaikan.
- Menekan Mulai dua kali membocorkan proyeksi/VirtualDisplay lama (dan callback `onStop` dapat mematikan service).
- Pemrosesan CV frame berjalan di thread utama; kini di thread latar, state tetap di thread utama.
- Pemeriksaan keberadaan model membuka assets tiap 0,5 detik; kini di-cache.
- Tangan yang "tumbuh" karena deteksi makin lengkap tidak lagi membuat riwayat macet; salah baca satu kartu diabaikan, bukan dianggap ronde baru.

**Lainnya**
- Panel dirapikan (dari ±22 elemen jadi ±10): tampilan utama hanya saran, indikator ringkas, pilihan ujung saat ambigu, Saran di layar, Reset ronde, dan Tutup. Arah giliran, kecepatan baca, koreksi ujung meja, dan log dilipat di "Pengaturan". Alat panah manual (koordinat X,Y), "Perbarui pembacaan layar", dan "Analisis sekarang" dihapus karena saran dan panah kini otomatis.
- Interval baca layar default 0,5 dtk (sebelumnya 0,9 dtk); tombol "Kecepatan baca" untuk kembali ke normal.
- Banner saran besar di tengah layar game (di atas meja): "Pasang [6|2] di ujung 6 • AI 54%", "Buka dengan [6|6]", atau "PASS". Ikut tombol "Saran di layar".
- Rekomendasi menyebut nomor ujung ("di ujung 6"); sisi kiri/kanan fisik hanya ditampilkan bila pasti.
- Saran cadangan (hitungan sederhana) diberi label "bukan AI".
- Notebook lama dipindah ke `colab/legacy/`.

## v0.6.1
- Fix: rekomendasi ONNX kini hanya memilih aksi legal (kartu harus cocok dengan ujung meja di sisi yang dipilih) lewat LegalMoveValidator; sebelumnya bisa menyarankan langkah ilegal. Jika tidak ada langkah legal -> NO_LEGAL_MOVE (kemungkinan pass).
- Fix: onDestroy tidak lagi memuat model ONNX hanya untuk menutupnya (lazy dipaksa init saat service berhenti).
- Fix: pesan error rekomendasi tidak lagi selalu menyuruh memasang model (membedakan MODEL_UNAVAILABLE, NEED_VALID_STATE, NO_LEGAL_MOVE).
- Fix: bitmap frame di-recycle juga saat terjadi exception sebelum OCR dimulai (kebocoran memori).
- Tambah workflow GitHub Actions untuk build APK debug tanpa PC.

## v0.6.0
- Menambahkan `OnnxStrategyEngine` untuk inferensi model policy ONNX lokal di Android.
- Menambahkan tombol rekomendasi AI: keluaran menyebut kartu tangan (slot) dan sisi penempatan LEFT/RIGHT beserta confidence.
- Tidak menambahkan bot atau rule-based recommendation. Pemilihan aksi berasal dari skor model terlatih.
- Menambahkan dependency ONNX Runtime Android dan direktori `assets/models/`.
- Menambahkan notebook Google Colab supervised training + export `gaple_policy.onnx`.
- Model tidak disertakan: belum ada dataset keputusan berlabel yang tervalidasi untuk melatih model nyata.

## v0.5.1
- Bug-fix release; mempertahankan CV/ROI, state, riwayat, overlay, dan antarmuka StrategyEngine.

## v0.7.0
- Added initial automatic seven-slot hand layout estimation in the lower screen region.
- Automatically builds a GameState only when seven unique hand tiles pass a confidence gate and board ends are supplied.
- AI recommendation now anchors the overlay arrow to the detected recommended tile.
- Removed mandatory manual hand-tile and ROI entry from the primary assistant UI.
- Explicitly documents that layout/pip recognition is heuristic and board-end recognition and trained ONNX models remain outstanding.


## 0.7.1
- Invalidasi GameState dan panah rekomendasi ketika pembacaan layar terbaru gagal.
- Tolak rekomendasi dari frame lebih tua dari 2,5 detik.
- Naikkan ambang confidence pembacaan tujuh kartu menjadi 0,65.
- Perjelas batasan bahwa ujung meja masih manual dan model vision/strategy terlatih belum disertakan.

\n## v0.7.2
- Menyesuaikan locator kartu tangan dengan screenshot dan video Higgs Domino Island yang diberikan: area tangan landscape di bagian bawah layar, kartu berwajah terang dan tersusun terpusat.
- Mengganti pembagian layar menjadi tujuh slot sama lebar dengan deteksi kandidat kartu berdasarkan profil kolom terang, sehingga jumlah kartu yang terlihat dapat dideteksi dinamis (1–7).
- Menghindari kandidat UI/avatar yang terlalu sempit dan tidak membuat slot jika kartu tidak terlihat.
- Overlay menampilkan jumlah kartu yang terbaca dan menjelaskan bahwa policy ONNX saat ini masih membutuhkan tepat tujuh kartu.
- Batasan tetap: deteksi pip bersifat heuristik; deteksi kartu meja/ujung kiri-kanan belum otomatis; model vision dan model strategi terlatih belum disertakan.

## v0.8.0
- Menu Model AI: impor (.onnx), status, dan hapus; model divalidasi (input [1,32], output [1,14]).
- Model dimuat ulang otomatis saat diganti.
- Panel mengambang bisa dikecilkan menjadi gelembung yang dapat digeser.
- Indikator status di panel, warna tombol aktif/ditekan, dan cincin gelembung (hijau siap, merah belum).
- Membaca angka sisa kartu lawan di baris bawah layar dan mengecek kecocokannya dengan kartu tangan.
- Pelacak kartu keluar, riwayat lewat per pemain, reset otomatis/manual per ronde.
- Saran hitungan dari kartu sendiri (1-7 kartu), terpisah dari rekomendasi model AI.
- Saran nomor 1 tampil di layar game; overlay panah tidak lagi menghalangi sentuhan di Android 12+; teks panel tidak memicu deteksi lewat palsu.
- Persentase keyakinan baca di atas tiap kartu; kartu dengan sisi kosong tidak lagi otomatis ditolak.
- Model RL dijalankan otomatis dan hasilnya tampil di layar; hitungan sederhana hanya cadangan berlabel "bukan AI".
- Ujung meja, saran, dan panah lama dihapus saat meja berubah atau ronde baru.
