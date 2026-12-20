# Desain singkat: aplikasi probe HuBERT NPU (`testapps/npuprobe`)

Tanggal: 2026-12-20
Status: disetujui pengguna di percakapan ("Ya, setuju").

## Maksud dan alasan

HuBERT NPU di MediaTek MT6878 gagal verifikasi: graf 360 MB / 538 operator berhasil
ditulis dan dikompilasi (~29 dtk), inference jalan (~150 ms), tetapi keluaran NPU berisi
**NaN** pada ketiga sampel validasi sehingga cosine NaN < ambang 0.95. Vokoder NPU dan
pitch RMVPE NPU di perangkat yang sama berjalan normal, jadi masalahnya ada di salah satu
operator yang hanya dipakai HuBERT (belum pernah terbukti di NPU): `FULLY_CONNECTED`,
`BATCH_MATMUL`, `SOFTMAX`, `GELU`, `MEAN`/`SQRT`/`DIV` (LayerNorm/GroupNorm), `RESHAPE`,
`TRANSPOSE`, `PAD`.

Membuat aplikasi probe terpisah supaya eksperimen bisa dilakukan cepat berulang kali
tanpa mengganggu aplikasi utama dan tanpa risiko merusak alur yang sudah lolos uji
perangkat. Begitu operator/tahap penyebab NaN ditemukan dan kandidat perbaikan lolos
verifikasi cosine, perbaikannya disalin ke `MtkHubert.kt` di aplikasi utama.

## Tujuan / bukan tujuan

- Tujuan: mereproduksi NaN, menemukan operator/tahap pertama yang menghasilkan NaN,
  menguji kandidat perbaikan (mis. ganti operator, pindah tahap ke CPU), dan mengekspor
  hasilnya sebagai log yang bisa dibaca.
- Bukan tujuan: menggantikan aplikasi utama, menyentuh alur MicMask, butuh Shizuku,
  atau menambah fitur produk.

## Pendekatan

- **A. Modul `testapps/npuprobe` di repo yang sama (dipilih).** Mengikuti pola
  `testapps/perftest`; APK terpisah `com.danzfadlullah.npuprobe`; CI yang sama membangunnya
  dan menerbitkannya sebagai aset `npuprobe-release.apk` di release `dev-build`. Memakai
  LiteRT 2.4.2 + runtime NPU MediaTek yang sama dengan aplikasi utama sehingga hasilnya
  bisa dipindahkan apa adanya.
- **B. Repo terpisah.** Tidak perlu: menambah overhead CI, signing, dan sinkronisasi versi
  LiteRT tanpa keuntungan.
- **C. Layar diagnostik tersembunyi di aplikasi utama.** Ditolak pengguna: ingin aplikasi
  sendiri agar eksperimen bebas dan aplikasi utama tetap stabil.

## Rancangan

- Modul `:npuprobe` di `testapps/npuprobe`, `applicationId = "com.danzfadlullah.npuprobe"`,
  `minSdk 26`, `targetSdk 34`, `compileSdk 37`, hanya `arm64-v8a`, signing memakai
  `signingProps` yang sama dengan `:app`. UI Android View sederhana (tanpa Compose) berisi
  tombol mulai, daftar hasil per uji, dan tombol bagikan log.
- Dependensi: `com.google.ai.edge.litert:litert:2.4.2`,
  `com.google.ai.edge.litert:litert-npu-runtime-mediatek:2.4.2`,
  `com.google.flatbuffers:flatbuffers-java:24.3.25`. Manifest mendeklarasikan
  `uses-native-library` yang sama dengan `testapps/perftest`.
- Sumber model: pengguna memilih `hubert_dyn8.onnx` lewat pemilih file (SAF), atau aplikasi
  mengunduh dari backup `models-v1` (URL + SHA-256 + ukuran dari `models.json`) dan
  memverifikasinya.
- Penulis TFLite: salinan minimal dari `MtkVocoder.G`/`write` dan pembentuk graf
  `MtkHubert` di dalam modul probe (tidak mengimpor `:app`), sehingga probe tetap
  berjalan walau aplikasi utama berubah.
- Tangga uji berurutan, tiap baris hasil dicatat (nama uji, jalur, ms, NaN/tidak, cosine
  vs CPU, max abs diff):
  1. **Uji per-operator**: graf mini untuk `LayerNorm` (MEAN/SUB/MUL/SQRT/DIV/ADD),
     `GELU`, `SOFTMAX`, `BATCH_MATMUL` (adj_y), `FULLY_CONNECTED`, `RESHAPE`/`TRANSPOSE`,
     `PAD`/`SLICE`/`CONCAT`. Dijalankan di NPU dan CPU dengan input sama.
  2. **Bisect tahap HuBERT**: graf berhenti di feature extractor saja, +proj, +pos_conv,
     lalu +lapisan transformer ke-k; tensor antara diekspos sebagai output tambahan agar
     satu kompilasi menjawab tahap mana yang pertama NaN.
  3. **Graf penuh**: reproduksi persis graf `MtkHubert` (harus NaN), lalu kandidat
     perbaikan (operator diganti / tahap dipindah ke CPU) sampai cosine lolos >= 0.95.
- Hasil ditulis ke file log di cache aplikasi dan bisa dibagikan lewat tombol bagikan.

## Yang diserahkan ke pelaksana

- Detail API LiteRT yang dipakai (CompiledModel/Environment/CacheCtx) mengikuti kode
  `MtkVocoder.kt`/`MtkHubert.kt` yang sudah ada.
- Ukuran graf mini dan nilai input uji ditentukan pelaksana.
- Langkah CI: menambah `:npuprobe:assembleRelease` di job build dan menyalin APK-nya ke
  release berjalan; tidak mengubah langkah aplikasi utama.

## Revisi 2 (permintaan pengguna, 20 Des)

Supaya sesederhana mungkin:

- **Satu tombol utama saja.** Label berubah sesuai keadaan: "Model belum ada, unduh atau impor dulu"
  saat model belum siap; "Mulai uji" saat siap.
- **Model wajib ada dulu**, seperti MicMask meminta model esensial: menekan tombol saat model belum
  ada membuka dialog dua pilihan (Unduh 117 MB dari backup `models-v1`, atau Impor file).
- **Satu tombol menjalankan semua uji berurutan**: info perangkat, uji operator, bisect tahap, lalu
  graf penuh dengan empat varian (exact, exact + skalar rank-1, GELU tanh, LayerNorm RSQRT).
- **Log tersimpan otomatis ke folder Download** setiap tahap selesai (dan sekali di akhir dengan
  Toast berisi path); tidak ada tombol bagikan/bersihkan.
