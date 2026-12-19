# Backup model esensial (release `models-v1`)

Ketujuh file model yang dipakai fork ini disimpan sebagai **release asset** di repo ini
(tag `models-v1`), identik byte-per-byte dengan manifest resmi `models.json`
(CNB `taocrypt/MicMask`). Ini cadangan bila repositori upstream tidak lagi menyediakan file-nya.
Model **tidak** pernah di-commit ke git (ukuran >100 MB/file ditolak git biasa; release asset muat).

Sumber utama tetap repo resmi: `https://cnb.build/taocrypt/MicMask` (app memverifikasi
sha256 sendiri saat download in-app). Backup ini hanya untuk keadaan darurat.

| File | Ukuran (byte) | sha256 | Fungsi |
|---|---|---|---|
| `hubert_dyn8.onnx` | 123262434 | `a2e68d92b6f172c5bbffcae0c957c21e2edfd638f91bd1833ecdd6c176f65cd0` | HuBERT fitur konten (INT8 dynamic) — wajib |
| `rmvpe_q8.onnx` | 98579742 | `ef3d4ffedb4da891b5535c055211d39918fd45839159191e7588c847bbb84129` | Pitch RMVPE (INT8 static) — wajib |
| `atri_net_g_t1024_q8.onnx` | 47609252 | `c9d131bd470ca5d1f9b140bc53fb41b303aeab5cf96f95a9e7f86c28058cdee9` | net_g sentence-level (file conversion) — wajib |
| `index_mobile.bin` | 31547480 | `e21c910c1c5eda4b943de4d71759584c35c08b189ee3922f1baca6e09450f7fc` | Indeks FAISS (file conversion) — opsional |
| `fcpe_q8.onnx` | 14787314 | `46c0e81a0d115e068f49df8d957fb29cc19d7e101b23013ce933e190de84f7e6` | Pitch FCPE alternatif (real-time) — opsional |
| `atri48_stream_qdq.onnx` | 41737728 | `08c3677c815cb91c94c756d952c7449cd8aa14f7bd8ad13479fb11432a3cb49b` | Synth streaming ATRI tier 0,3s (real-time) |
| `atri48_stream_b50_qdq.onnx` | 41832125 | `31d35337ea0e46ec5ab1314647a9ca0d1ee143fbb67e1d9ed11af8845e795cac` | Synth streaming ATRI tier 0,5s (real-time) |

## Pakai sebagai repo alternatif in-app

Repo ini publik, dan `models.json` di root repo menunjuk ke asset release `models-v1` di atas.
Di app: **Settings → Model repository → Tambah repositori** → isi
`https://github.com/danzfadlullah/micmask-id`. App mengambil `models.json` dari GitHub raw,
mengunduh dari release asset repo ini, dan memverifikasi sha256+ukuran per file seperti biasa.
Manifest hanya berisi suara atri48 + base + file-conversion + FCPE (sumber unggulan tetap
`https://cnb.build/taocrypt/MicMask` untuk 14 suara penuh).

## Restore

1. Unduh file dari release `models-v1` ke ponsel (atau via `gh release download models-v1`).
2. Verifikasi sha256 cocok dengan tabel di atas, lalu salah satu:
   - **Lewat app (disarankan)**: MicMask ID → tab Voice → AI Voice → 「导入模型」(Impor model),
     pilih ketujuh file sekaligus (multi-pilih). App memvalidasi ONNX sebelum menyimpan.
   - **Letakkan manual**: salin ke `Android/data/com.danzfadlullah.micmask/files/models/`
     (Android 11+ kadang ada issue kepemilikan file via adb push; impor lewat app paling aman).

## Lisensi / hak cipta

Suara ATRI (atri48 / atri_net_g) adalah karakter berhak cipta ANIPLEX.EXE / Frontwing.
Backup ini untuk **pemakaian pribadi pemilik repo saja** — jangan disebarluaskan atau diperjualbelikan.
Kode fork tetap GPL-3.0 (lihat LICENSE).
