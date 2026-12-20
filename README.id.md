# MicMask Plus

[English](README.md) | Bahasa Indonesia | [中文（上游）](README.zh.md)

Fork pribadi dari [MicMask](https://github.com/Taocrypt/MicMask) (voice changer Android real-time
berbasis RVC), dirombak untuk pemakaian pribadi di perangkat MediaTek Dimensity 7300 dengan
**antarmuka Bahasa Indonesia yang ramah** dan beberapa penyederhanaan. Kode upstream tetap GPL-3.0;
fork ini berlisensi GPL-3.0 yang sama (lihat [LICENSE](LICENSE) dan [NOTICE.md](NOTICE.md)).

> Ini proyek personal satu orang, bukan rilis komunitas. Fitur dan perbaikan upstream yang belum
> masuk fork ini bisa saja tertinggal — untuk versi resmi terbaru, memakai upstream langsung selalu
> pilihan yang aman.

## Yang berubah dari upstream

| Area | MicMask Plus |
|---|---|
| Bahasa | UI penuh Bahasa Indonesia (“kamu”, kalimat pendek), termasuk nama tampilan preset efek suara |
| Mode jalan | **Wajib Shizuku (atau ROOT bila ada)** — mode Normal/speaker dihapus; tanpa izin, app meminta otorisasi, tidak jatuh ke mode lain |
| Repo model bawaan | Dua repo sudah terpasang sejak pertama jalan: resmi `cnb.build/taocrypt/MicMask`, lalu backup fork ini (release `models-v1`) — tidak perlu mengetik URL |
| Wizard pertama | Panduan awal sekali jalan: unduh model esensial (HuBERT, RMVPE, synth ATRI, sentence model) lalu **benchmark otomatis** dan langsung menerapkan tier/vokoder/utas terbaik untuk perangkatmu. Bisa diulang kapan pun dari Pengaturan → Tampilan |
| Fitur eksperimental | Setiap aktivasi fitur bereksperimental/NPU menampilkan popup penjelas (apa yang terjadi, kelebihan, kekurangan) dengan opsi “jangan ingatkan lagi” per fitur |
| Log | Ekspor log kini berdampingan plain-text (`.log`) selain ZIP, langsung terbaca tanpa perlu membuka zip |
| Identitas | Nama tampil “MicMask Plus” (package tetap, lihat catatan di bawah) |

Catatan package: nama package tetap `com.danzfadlullah.micmask` agar data dan izin Shizuku tidak
hilang saat berganti nama tampil.

## Download

- **APK**: release rolling [`dev-build`](https://github.com/danzfadlullah/micmask-id/releases/tag/dev-build)
  (asset `app-debug.apk`, ditimpa tiap build CI). Repo ini publik — unduh tanpa login:
  <https://github.com/danzfadlullah/micmask-id/releases/download/dev-build/app-debug.apk>
- **Model**: unduh langsung dari dalam app (repo bawaan sudah terpasang), atau dari backup
  [`models-v1`](https://github.com/danzfadlullah/micmask-id/releases/tag/models-v1) — lihat
  [docs/models-backup.md](docs/models-backup.md) untuk tabel sha256 + cara restore.

Sumber utama model tetap repo resmi upstream; backup fork hanya cadangan bila upstream tidak lagi
menyediakannya. Suara ATRI adalah karakter berhak cipta ANIPLEX.EXE/Frontwing — untuk pemakaian
pribadi saja, jangan disebarluaskan atau diperjualbelikan.

## Build

Build CI adalah jalur utama (host ARM64 lokal tidak bisa menjalankan NDK/build-tools x86_64):

```bash
gh workflow run fork-build.yml --ref main -R danzfadlullah/micmask-id
```

Workflow `fork-build.yml` memasang JDK 17 + Android SDK 37 + NDK 28.2 (ter-cache antar-run),
menjalankan `:app:assembleDebug :app:testDebugUnitTest`, lalu menerbitkan APK ke release
`dev-build` dengan **keystore debug stabil** (dari GitHub secret) sehingga update bisa langsung
ditimpa di perangkat. Syarat build lokal sama (JDK 17, SDK 37, NDK `28.2.13676358`, hanya arm64-v8a).

## Status & roadmap

- Perangkat target pengembangan: Infinix X6857 (Dimensity 7300 / MT6878, Android 16).
- NPU Dimensity terverifikasi jalan untuk vokoder + pitch RMVPE; HuBERT NPU belum tersedia
  (fallback CPU) — target optimasi berikutnya.
- Fitur cover lagu (pisah vokal otomatis on-device + konversi + campur) dalam rencana.

## Kredit & lisensi

MicMask Plus adalah fork dari [Taocrypt/MicMask](https://github.com/Taocrypt/MicMask) oleh
Taocrypt (GPL-3.0). Seluruh kredit upstream, lisensi pihak ketiga, dan NOTICE dipertahankan utuh
di [NOTICE.md](NOTICE.md); dokumentasi upstream (termasuk manual) ada di repo upstream dan salinan
lokalnya di folder `docs/` repo ini. Perubahan fork ini juga dilisensikan di bawah GPL-3.0.

Gunakan hanya suara milikmu sendiri atau yang sudah kamu peroleh izinnya. Dilarang memakai fork ini
untuk meniru orang lain tanpa izin, penipuan, atau penyebaran konten melanggar hukum.
