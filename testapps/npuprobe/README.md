# npuprobe: aplikasi uji HuBERT NPU

Aplikasi Android terpisah untuk mencari penyebab keluaran NaN HuBERT di NPU MediaTek
(MT6878) dan menguji kandidat perbaikan sebelum dipindah ke `MtkHubert.kt` aplikasi utama.

**Tidak dibangun oleh CI.** Workflow di repo hanya membangun aplikasi MicMask. Probe
dibangun lokal, sesuai permintaan pemilik proyek.

## Pakai

1. Pasang `npuprobe-release.apk`.
2. Buka aplikasi. Satu tombol utama:
   - **Model belum ada, unduh atau impor dulu** → dialog: *Unduh* (117 MB, `hubert_dyn8.onnx`
     dari backup `models-v1`, diverifikasi SHA-256) atau *Impor file*.
   - **Mulai uji** → menjalankan semua uji berurutan: info perangkat, uji operator
     (LayerNorm, GELU, Softmax, BMM adj_y, FC, reshape/transpose, pad/slice/concat),
     bisect tahap HuBERT, lalu graf penuh dengan empat varian (exact, exact + skalar rank-1,
     GELU tanh, LayerNorm RSQRT).
3. Seluruh hasil dipaket jadi satu ZIP di folder **Download** (`npuprobe_<tanggal>.zip`) berisi:
   `log.txt` (log lengkap), `ringkas.txt` (baris hasil penting: NaN, cosine, tahap menyimpang,
   ringkasan varian), dan `meta.txt` (waktu, perangkat, SoC, ABI, core, model).

## Build lokal

Butuh Android SDK (platform 37, build-tools 36), JDK 17, dan `signing.properties`
(`storeFile`, `storePassword`, `keyAlias`, `keyPassword`).

Host Linux x86_64:

```bash
./gradlew :npuprobe:assembleRelease -PsigningProps=signing.properties
# hasil: testapps/npuprobe/build/outputs/apk/release/npuprobe-release.apk
```

Host Linux ARM64 (aapt2 resmi hanya x86_64): jalankan aapt2 x86_64 lewat qemu dan berikan
lewat `android.aapt2FromMavenOverride`. Nama file **harus** `aapt2` (AGP memeriksa akhiran
nama). Contoh wrapper:

```sh
#!/bin/sh
if [ "$1" = "version" ]; then
  exec /usr/bin/qemu-x86_64-static "$ANDROID_HOME/build-tools/36.0.0/aapt2" "$@" 2>&1
fi
exec /usr/bin/qemu-x86_64-static "$ANDROID_HOME/build-tools/36.0.0/aapt2" "$@"
```

```bash
./gradlew :npuprobe:assembleRelease -PsigningProps=signing.properties \
  -Pandroid.aapt2FromMavenOverride=/path/ke/aapt2
```

Catatan: aapt2 mencetak `version` ke stderr, sedangkan AGP membacanya dari stdout, jadi
khusus subcommand `version` aliran itu digabung.