<div align="center">

# MicMask Plus

<p align="center">
  <img src="docs/screenshots/micmask-plus-logo.png" width="180" alt="Logo MicMask Plus">
</p>

Pengubah suara RVC real-time untuk Android. Fork pribadi dari [Taocrypt/MicMask](https://github.com/Taocrypt/MicMask) yang disesuaikan untuk perangkat MediaTek Dimensity 7300.

<p>
  <a href="https://github.com/danzfadlullah/MicMask-Plus/releases/latest"><img src="https://img.shields.io/badge/versi-1.0.2-1f6feb?style=flat-square" alt="Versi 1.0.2"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B%20%7C%20arm64--v8a-3ddc84?style=flat-square" alt="Android 8.0+ arm64-v8a">
  <a href="LICENSE"><img src="https://img.shields.io/badge/lisensi-GPL--3.0-555555?style=flat-square" alt="Lisensi GPL-3.0"></a>
</p>

[English](README.md) · **Bahasa Indonesia** · [中文](README.zh.md)

[Yang berubah](#yang-berubah-dari-upstream) · [Instalasi](#instalasi) · [Penggunaan awal](#penggunaan-awal) · [Perangkat & NPU](#status-perangkat-dan-npu) · [Build](#build) · [Lisensi](#lisensi-dan-kredit)

</div>

> Ini proyek pribadi satu orang, bukan rilis komunitas. Perbaikan dari upstream bisa tertinggal di fork ini. Kalau kamu mencari versi resmi terbaru, gunakan [Taocrypt/MicMask](https://github.com/Taocrypt/MicMask).

## Yang berubah dari upstream

| Area | MicMask Plus |
| --- | --- |
| Bahasa | Bahasa dasar sekarang Bahasa Inggris (`app/src/main/assets/i18n/`). Terjemahan Bahasa Indonesia (`id.json`) dan Mandarin (`zh.json`) memakai kunci Bahasa Inggris. App mengikuti bahasa sistem kecuali diubah manual. |
| Mode jalan | Wajib Shizuku atau ROOT. Mode Normal lewat speaker dihapus; kalau izin belum ada, app meminta otorisasi alih-alih jatuh ke mode lain. |
| Repo model bawaan | Saat pertama kali dibuka, dua repo langsung terpasang berurutan (`PresetRepos.kt`): upstream `cnb.build/taocrypt/MicMask`, lalu backup fork ini (`models-v1`). |
| Wizard awal | Mengunduh model esensial yang belum ada, menjalankan benchmark preset Latensi / Seimbang / Kualitas di jalur ORT, NEON, dan NPU, lalu menerapkan pilihanmu. |
| Fitur eksperimental | Setiap fitur eksperimental atau NPU memunculkan dialog penjelas berisi kelebihan dan kekurangannya, dengan opsi untuk tidak menanyakan lagi per fitur (`ExperimentalSpecs.kt`). |
| Cover lagu | Menyediakan halaman Cover (`CoverPage.kt`) untuk pisah vokal langsung di perangkat memakai `Kim_Vocal_2.onnx` (UVR MDX-Net), diunduh sesuai kebutuhan dari Hugging Face dengan cek SHA-256. |
| Log | Ekspor log menyertakan salinan `.log` plain-text di samping arsip ZIP (`LogPlainExport.kt`) agar bisa dibaca tanpa mengekstrak zip. |
| Dokumentasi | `docs/manual.md` sudah diterjemahkan ke Bahasa Inggris dan diambil dari repo fork ini. |
| Pembaruan | Updater hybrid di dalam app (`Updater.kt`): kanal Stabil melacak rilis bertag `v*` dan kanal Dev melacak `dev-build` bergulir lewat `update.json` serta `build_stamp`, lengkap dengan cek SHA-256 sebelum pasang. |
| Plugin Tailscale | Rilis plugin (`ts-plugin-v0.1.0` dan `ts-plugin-v0.1.1`) dicerminkan ke repo ini dengan URL manifest yang diperbarui. |
| Identitas | Nama tampil **MicMask Plus**. Versi saat ini `1.0.2` (terpisah dari `2.x` upstream), dengan `versionCode` `210` yang monoton dan package tetap `com.danzfadlullah.micmask` supaya update tidak menghapus data dan izin Shizuku. |

## Instalasi

Unduh APK stabil terbaru dari [GitHub Releases](https://github.com/danzfadlullah/MicMask-Plus/releases/latest) (atau pilih kanal [`dev-build`](https://github.com/danzfadlullah/MicMask-Plus/releases/tag/dev-build) dari **Tentang → Kanal pembaruan**). Semua build CI memakai keystore stabil sehingga update bisa langsung menimpa versi sebelumnya:

- **Unduhan stabil:** [app-release.apk (v1.0.2)](https://github.com/danzfadlullah/MicMask-Plus/releases/download/v1.0.2/app-release.apk) (khusus `arm64-v8a`)
- **Unduhan dev bergulir:** [app-release.apk (dev-build)](https://github.com/danzfadlullah/MicMask-Plus/releases/download/dev-build/app-release.apk)
- **Kebutuhan:** Android 8.0+ (`minSdk 26`; injeksi Shizuku butuh Android 10+), perangkat `arm64-v8a`, dan [Shizuku](https://shizuku.rikka.app/) atau ROOT.

Model suara **tidak** dibundel di dalam APK. Unduh langsung dari repo bawaan di dalam app, atau cek daftar file backup di [docs/models-backup.md](docs/models-backup.md).

## Penggunaan awal

<details>
<summary>Langkah cepat mulai (4 langkah)</summary>

1. Pasang [app-release.apk](https://github.com/danzfadlullah/MicMask-Plus/releases/download/v1.0.2/app-release.apk) lalu berikan izin mikrofon.
2. Jalankan Shizuku (atau aktifkan ROOT) dan izinkan MicMask Plus saat dialog otorisasi muncul.
3. Biarkan wizard awal mengunduh model esensial (`hubert_dyn8.onnx`, `rmvpe_q8.onnx`, `atri_net_g_t1024_q8.onnx`, serta synth streaming) dan menyelesaikan benchmark. Pilih preset yang ingin diterapkan.
4. Pilih suara, atur pergeseran nada jika perlu, lalu mulai ubah suara. Pakai earphone agar tidak muncul gema dari speaker.

Penjelasan parameter lengkap dan pemecahan masalah ada di [manual pengguna (Bahasa Inggris)](docs/manual.md) dan bagian [FAQ & troubleshooting](docs/manual.md#faq-and-troubleshooting).

</details>

<details>
<summary>Model backup dan model pisah vokal</summary>

Sumber utama model tetap repo resmi `https://cnb.build/taocrypt/MicMask`. Fork ini menyimpan dua acuan terpisah:

- **Backup model RVC esensial (`models-v1`):** 7 file yang dicadangkan identik byte-per-byte lengkap dengan checksum SHA-256 dan cara restore di [docs/models-backup.md](docs/models-backup.md).
- **Pisah vokal (`Kim_Vocal_2.onnx`):** Diunduh langsung oleh perangkat dari `aaatmy/uvr-mdx-net-onnx` di Hugging Face (`CoverModel.kt`) lalu diverifikasi ukuran (`66759214` byte) dan SHA-256 sebelum dipakai. File bobot model tidak didistribusikan ulang di repo ini.

Suara ATRI (`atri48` / `atri_net_g`) adalah karakter berhak cipta ANIPLEX.EXE / Frontwing. Pakai hanya untuk uji coba pribadi dan jangan disebarluaskan atau diperjualbelikan.

</details>

## Status perangkat dan NPU

- **Perangkat uji utama:** Infinix X6857 (MediaTek Dimensity 7300 / MT6878, Android 16).
- **Vokoder dan pitch RMVPE:** Jalur NPU Dimensity berjalan di perangkat target.
- **HuBERT di NPU MediaTek:** Masih dalam pengujian aktif di `main` (`MtkHubert.kt` memakai normalisasi depthwise-mean, `eps` diskalakan x16, cache `mtkhub6`, dan verifikasi median cosine terhadap CPU). Jika verifikasi gagal atau NPU lebih lambat, inferensi otomatis kembali ke CPU.
- **Pengujian operator terpisah:** Kode probe NPU MediaTek dipisahkan ke branch [`npu-probe`](https://github.com/danzfadlullah/MicMask-Plus/tree/npu-probe) agar branch `main` hanya berisi aplikasi MicMask Plus.

<details>
<summary>Rencana berikutnya</summary>

- Menyelesaikan verifikasi kecepatan dan akurasi HuBERT NPU di Dimensity 7300 (`mtkhub6` dibanding fallback CPU).
- Menyempurnakan alur cover lagu di perangkat (pisah vokal, konversi RVC, dan pencampuran ulang).
- Menjaga keselarasan manual Bahasa Inggris dengan kunci terjemahan `id.json` dan `zh.json` seiring perubahan fitur.

</details>

## Build

Jalur build utama adalah GitHub Actions karena host ARM64 lokal tidak bisa menjalankan toolchain NDK Android x86_64 secara langsung.

```bash
# Build dev bergulir
gh workflow run fork-build.yml --ref main -R danzfadlullah/MicMask-Plus -f channel=dev

# Rilis stabil sesuai versionName di app/build.gradle.kts
gh workflow run fork-build.yml --ref main -R danzfadlullah/MicMask-Plus -f channel=stable
```

<details>
<summary>Perintah CI dan kebutuhan build lokal</summary>

Workflow [`fork-build.yml`](.github/workflows/fork-build.yml) memasang JDK 17, Android SDK 37, NDK `28.2.13676358`, dan CMake `3.22.1`, lalu menjalankan:

```bash
./gradlew --no-daemon --parallel --build-cache :app:assembleRelease :app:testDebugUnitTest -PsigningProps=signing.properties
```

Jika secret `MICMASK_DEBUG_KEYSTORE` tersedia di GitHub Secrets, CI menandatangani APK release dengan keystore debug stabil tersebut sebelum menimpa asset di release `dev-build`. Build lokal membutuhkan versi JDK, SDK, dan NDK yang sama serta hanya menargetkan `arm64-v8a`.

</details>

## Lisensi dan kredit

MicMask Plus adalah fork berlisensi GPL-3.0 dari [Taocrypt/MicMask](https://github.com/Taocrypt/MicMask). Seluruh kredit upstream, lisensi pihak ketiga, dan pemberitahuan dipertahankan di [NOTICE.md](NOTICE.md) dan [LICENSE](LICENSE).

Gunakan hanya suaramu sendiri atau suara yang sudah kamu peroleh izinnya. Jangan gunakan aplikasi ini untuk meniru orang lain tanpa izin, penipuan, atau konten yang melanggar hukum.
