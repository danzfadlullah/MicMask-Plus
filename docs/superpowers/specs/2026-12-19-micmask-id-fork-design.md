# Design: «MicMask ID», fork pribadi MicMask untuk Dimensity 7300 + Bahasa Indonesia

Tanggal: 2026-12-19 · Status: final draft, menunggu persetujuan user (semua pertanyaan builder check terjawab, lihat §10)
Akan dipindah & di-commit ke `docs/superpowers/specs/` di repo fork setelah Fase 0.

## 1. Intent & why

User ingin **versi pribadinya sendiri** dari MicMask (voice changer Android real-time berbasis RVC,
upstream: `Taocrypt/MicMask`, GPL-3.0) dengan dua sasaran:

1. **Bahasa Indonesia penuh** di seluruh UI.
2. **Optimal untuk perangkat Mediatek milik user**, khususnya NPU: Infinix X6857,
   Dimensity 7300 (MT6878, APU 655), Mali-G615 MC2, Android 16 (SDK 36), layar HD+.

Mengapa fork, bukan kontribusi upstream: user menyatakan ingin «versi sendiri», scope personal
(bukan rilis komunitas), dan kerja optimasi NPU di MT6878 perlu iterasi cepat dengan device asli.

Fondasi yang sudah ada di upstream (jangan dibangun ulang):

- Jalur NPU Mediatek **eksperimental** (sejak 2.1.4-alpha.7): `MtkVocoder.kt` / `MtkHubert.kt` /
  `MtkRmvpe.kt`, LiteRT 2.4.2 + `litert-npu-runtime-mediatek`; graf .tflite ditulis on-device dari
  bobot ONNX, verifikasi kosinus vs CPU, fallback CPU otomatis. **Baru diuji di D9400/9500.**
- Google AI Edge resmi mencantumkan **Dimensity 7300 (MT6878)** sebagai SoC didukung LiteRT/NeuroPilot.
  Gate upstream: «天玑 + Android 12+ + LiteRT认为可用»; kalau LiteRT bilang unsupported tetap dicoba,
  gagal lalu CPU. Mode auto sengaja TIDAK mencoba NPU (fase testing), ini yang diubah di fork
  setelah terverifikasi.
- i18n: literal Mandarin di source = key; `assets/i18n/en.json` (**2.277 string**); `I18n.kt`
  (lang: 0=ikuti sistem, 1=zh, 2=en); resource Android punya `values-en/` (strings.xml, crash.xml).
- Vocoder NEON fp16 (ARMv8.2), FCPE (pitch opsional, ±1/4 biaya RMVPE), `BenchThreadTune`,
  tier 0,3 s / 0,5 s (b50), benchmark otomatis pilihan tier.

## 2. Keputusan user (sudah disepakati)

- **Pendekatan A, fork bertahap**: Fase 0 fondasi, 1 Bahasa Indonesia, 2 NPU D7300, 3 tuning mid-range.
- Scope **personal**, device target: Infinix X6857 (D7300). Bukan dukungan multi-device.
- **Berdampingan** dengan MicMask original 2.1.3 yang sudah terpasang (`com.taocrypt.micmask`):
  applicationId baru + label app sendiri; ikon upstream dipertahankan (tidak membuat aset baru
  tanpa instruksi user). Reviewer memverifikasi semua provider authority app memakai
  `${applicationId}`, jadi berdampingan aman.
- Nama repo fork: **`danzfadlullah/micmask-id`** (usulan, tidak ada keberatan dari user).
- **Otomasi UI tersedia via MCP `phone`** (katalog terverifikasi 2026-12-19: `tap`, `find_and_tap`,
  `click_node`, `query_screen`, `set_node_text`, `wait_for_text`, `gesture`, `scroll_to_find`;
  sisi baca sudah dibuktikan reviewer bekerja di device ini). Agen bisa menavigasi dan menap UI
  sendiri untuk scan layar, regresi, dan sampling berulang. **Default: minta izin user dulu sebelum
  sesi yang menap device-nya.** User tetap penilai akhir kualitas suara (subjektif, tak terotomasi).
- **Keputusan user atas 2 pertanyaan builder check (2026-12-19)**: inject BUKAN syarat keras
  (acceptance Fase 0 = suara ubahan terdengar via speaker/ear-return + inject dibuktikan bila ROM
  mengizinkan; fallback bila diblok = mode pasok-audio dalam-proses bila tersedia). Mekanisme log =
  patch fork ekspor plain-text + opsi allowlist `logcat` di host. Detail di §10.

## 3. Keputusan builder (default usulan, user boleh menolak saat approve)

- Repo **private** (build personal tidak memicu kewajiban distribusi GPL; kalau kelak disebarkan:
  repo public + GPL-3.0 + NOTICE utuh). Remote: `origin` = fork, `upstream` = Taocrypt/MicMask.
- Base: tag **v2.1.4-alpha.13** (rilis terbaru; ≥ alpha.7 wajib karena jalur NPU Mediatek ada di sana).
  Original yang terpasang 2.1.3 stabil; fork lebih baru, diterima untuk pemakaian pribadi.
- `applicationId` = `com.danzfadlullah.micmask`; `app_name` = «MicMask ID» (values/strings.xml).
- Signing: debug keystore (cukup untuk personal + berdampingan).
- Terjemahan: **2.277 key zh→id** di-draft oleh agen (lintang `en.json` untuk ambiguitas),
  user review istilah (khusus audio/voice). Placeholder `{0}{1}` dan token teknis
  (RMVPE, FCPE, NPU, ONNX, nama file model) tidak diterjemahkan.
- `values-id/strings.xml` + `values-id/crash.xml` (cermin `values-en/`) untuk string resource Android.
- `I18n.kt`: tambah lang=3 (id); «ikuti sistem»: locale id→id, zh→zh, selain itu→en.
  Opsi «Bahasa Indonesia» di picker bahasa settings (picker me-rebuild UI saat ganti bahasa,
  perilaku upstream dipertahankan).
- Updater in-app (cek rilis Taocrypt dari app): **dinonaktifkan** di fork (build personal di-update
  lewat sesi ini). Beacon telemetry otomatis mati di build lokal/fork (sudah diverifikasi reviewer),
  tidak perlu touched.
- **Model TIDAK PERNAH di-commit/push ke repo mana pun** (upstream juga tidak; suara ATRI = karakter
  berhak cipta ANIPLEX.EXE/Frontwing, pemakaian pribadi saja). Model ke device via download in-app:
  tambah repo **`https://cnb.build/taocrypt/MicMask`** di settings app (reviewer membuktikan
  `cnb.cool` 404 dari device ini, sedangkan `cnb.build` melayani `models.json` dengan sha256 cocok
  dengan cadangan di `micmask-models/`). Cadangan offline 7 file juga ada di workspace
  (`micmask-models/`, terverifikasi sha256).

## 4. Non-goals

- Tidak ada matrix dukungan chip selain keluarga D7300 (gate upstream dibiarkan; tidak menambah chip baru).
- Tidak ada PR/kontribusi ke upstream.
- Tidak ada redesign UI/tema (hanya bahasa + label fork; plus satu patch mekanis yang sudah disetujui:
  ekspor log plain-text).
- Tidak ada pekerjaan MeanVC2 / TTS GPT-SoVITS / sound pack.
- Tidak ada kanal rilis/update otomatis.
- Tidak ada redistribusi materi berhak cipta (model, aset karakter).

## 5. Constraints

- **Lisensi**: tetap GPL-3.0; LICENSE + NOTICE + kredit «参考项目» di halaman About tidak boleh dihapus.
- **Build di server ini** (belum ada toolchain): JDK 17, Android cmdline-tools + `platforms;android-37`
  + build-tools + **NDK 28.2.13676358** + CMake; Gradle wrapper; abi hanya arm64-v8a; compileSdk 37.
  Disk tersedia ±42 GB. GitHub + Google Maven terjangkau dari server (diverifikasi reviewer).
- **Loop device via MCP `phone`** (Shizuku aktif di device): `install_apk`, `launch_app`,
  `force_stop_app`, `clear_app_data`, `grant_permission`, `capture_screen_quiet` (screenshot tanpa
  prompt), otomasi UI (§2), `browse_files`, `read_file`, `search_files`, `list_downloads`.
  - `run_shell` **allowlist kosong**; user akan menambahkan prefix `logcat` di host app MCP bila mudah
    (bonus opsional: log live tanpa ekspor). Mekanisme utama: patch fork (§10).
  - Ekspor log app = **ZIP biner** ke `Downloads/MicMask`; `read_file` menolak binary; log mentah di
    direktori privat app tak terjangkau `browse_files`. Mekanisme (keputusan user): patch fork menulis
    ekspor **plain-text** ke Downloads juga, sehingga langsung terbaca `read_file`/`search_files`.
  - Transfer file workspace→device: verifikasi kemampuan **android-device skill** (workspace file
    bridge) untuk APK di Fase 0.
- **Device**: Infinix X6857, Android 16 (SDK 36), Shizuku aktif (mode inject butuh Shizuku/ROOT,
  Android 10+, terpenuhi). Original MicMask 2.1.3 terpasang untuk pembanding A/B.
- Tabel grup LiteRT mencatat `Mediatek_MT6878_ANDROID_15`; device Android 16 → kemungkinan gate versi
  OS perlu dicek/diakali di Fase 2 (risiko #1).

## 6. Fase & kriteria terima

### Fase 0, Fondasi
Isi: buat repo private `micmask-id` (base v2.1.4-alpha.13), clone ke `/root/workspace/micmask-id`,
commit design doc ini ke `docs/superpowers/specs/`, pasang toolchain server,
`./gradlew :app:assembleDebug` hijau, APK terpasang di device (transport terverifikasi), izin mic
di-grant via MCP, model diunduh in-app dari repo resmi (§3), patch kecil **ekspor log plain-text**
disiapkan (keputusan user, §10), app mencapai status «model ready», mode real-time + file conversion
jalan di CPU. **Aksi pertama: verifikasi satu tap harmless**
(setelah izin user) untuk membuktikan sisi tulis otomasi UI.
**Rekam baseline**: latensi baris status, tier yang terpilih otomatis, ada/tidaknya switch NPU di UI,
ekspor log plain-text berfungsi (patch disiapkan di fase ini). Simpan di `micmask-fork-baseline/` (workspace).
Terima: APK fork jalan end-to-end di X6857; angka baseline terdokumentasi (screenshot + log).
Definisi «real-time jalan» (keputusan user): suara ubahan **terdengar** via mode speaker/ear-return,
plus inject ke app target dibuktikan **bila ROM mengizinkan**; bila ROM memblokir inject
(ShellRouteGate), pakai mode pasok-audio dalam-proses bila tersedia, lalu terdokumentasi.
App target: belum ditentukan user, dipilih saat uji inject (calon default: aplikasi umum Indonesia,
mis. WhatsApp, atau sesuai pilihan user saat itu).

### Fase 1, Bahasa Indonesia
Isi: `assets/i18n/id.json` (2.277 key), patch `I18n.kt` (lang=3 + follow-system), opsi
«Bahasa Indonesia» di picker, `values-id/`, `app_name` «MicMask ID».
Terima: **scan otomatis semua layar** (query_screen + navigasi tap, sesuai izin user) untuk bocor
zh/en; laporan jumlah key fallback (target 0; fallback id→en→zh hanya untuk miss yang dilaporkan);
user menyetujui istilah teknis penting.

### Fase 2, NPU di MT6878
Isi: nyalakan switch NPU Mediatek (vocoder, HuBERT; RMVPE hanya jika user pakai RMVPE, FCPE tidak
lewat NPU), kumpulkan log kompilasi on-device + verifikasi, diagnosis & perbaiki (gate kompatibilitas
LiteRT di MT6878/Android 16, op-set graf, cache, crash guard), iterasi sampai tiap model: (a) lolos
verifikasi NPU (kosinus ≥ ambang upstream) ATAU (b) tidak kompatibel dengan alasan terdokumentasi +
fallback CPU bersih. Setelah terverifikasi: aktifkan NPU auto-attempt khusus MT6878 (histeresis +
fallback dipertahankan).
Terima: log menampilkan backend NPU aktif (atau kesimpulan ketidakcocokan terverifikasi) untuk tiap
model; nol crash; delta latensi terukur vs Fase 0 bila NPU jalan.
**Gerbang kejujuran**: kalau APU 655/runtime tidak kooperatif, deliverable = kesimpulan terverifikasi +
konfigurasi CPU terbaik. Tidak ada klaim NPU tanpa bukti log.

### Fase 3, Tuning mid-range
Isi: thread tuning 4×A78@2.5 + 4×A55@2.0 (pakai `BenchThreadTune`/`RvcScheduleTrial` yang ada);
bandingkan pitch RMVPE vs FCPE di device (latensi + kualitas subjective user; FCPE hanya memengaruhi
real-time); verifikasi tier 0,3 s vs 0,5 s (auto-benchmark upstream) dan set default yang tepat;
opsional: selidiki head HuBERT v1 (feat9/256-dim) vs v2 (768-dim) untuk kecepatan di D7300.
Terima: tabel before/after (latensi p50/p95 dari **sampling berulang terotomasi**) disetujui user;
default device ter-set; kualitas suara FCPE vs RMVPE diputuskan user.

## 7. Testing & evidence

- Setiap klaim fase didukung: screenshot (`capture_screen_quiet`), log (mekanisme menunggu §10-2),
  angka latensi dari status app/log. **Tidak ada klaim performa tanpa pengukuran.**
- A/B di device yang sama: original 2.1.3 vs fork (berdampingan, paket berbeda).
- Regresi: setelah tiap fase, alur inti (real-time start/stop, ganti音色, file conversion) dites ulang
  via navigasi otomatis + screenshot.

## 8. Risiko

1. **Gate LiteRT MT6878 di Android 16** (grup resmi tercatat Android 15) → Fase 2; kemungkinan perlu
   bump LiteRT 2.4.2 ke lebih baru; cek changelog dulu sebelum bump.
2. **Op-set graf Mtk\* belum teruji di APU 655** → bisa gagal kompilasi; mitigasi: fallback CPU + FCPE
   (rencana B yang wajar untuk mid-range).
3. **ShellRouteGate / ROM**: ROM yang shell-nya tidak punya `MODIFY_AUDIO_ROUTING` memblokir inject
   permanen (terdokumentasi di HUAWEI; belum diketahui untuk X6857/XOS/Android 16). Keputusan user:
   fallback = mode pasok-audio dalam-proses bila tersedia; fase NPU/tuning tidak bergantung pada inject.
4. **Akuisisi log**: mekanisme diputuskan user (patch ekspor plain-text di fork + opsi allowlist
   `logcat` di host). Sisa risiko: bila allowlist host tidak bisa disetel, plain-text patch tetap jadi
   mekanisme utama (friksi tinggal satu tap ekspor per snapshot).
5. **Volume terjemahan 2.277 key** → mekanis, tapi butuh 1 putaran review istilah oleh user.
6. **compileSdk 37** harus tersedia di SDK manager server (Android 16 sudah rilis; kemungkinan besar ada).
7. **Kepatuhan GPL/attribution** → LICENSE/NOTICE/kredit upstream utuh; README fork menyebut GPL-3.0 + link upstream.
8. **Hak cipta suara ATRI** → personal only; model tidak pernah masuk repo/shared mana pun.

## 9. Yang ditinggal ke builder

Detail implementasi: lokasi persis picker bahasa di UI settings, titik nonaktifkan updater, penamaan
versionName/versionCode, strategi branch (`main` = base upstream + commit fork di atasnya), perintah
instalasi toolchain server, protokol pengukuran baseline (durasi, tier, pengulangan), verifikasi file
bridge android-device skill untuk transfer APK, lokasi kode ekspor log untuk patch plain-text
(sudah disetujui user).

## 10. Hasil builder check & keputusan user (2026-12-19)

Reviewer sudah memverifikasi (tidak perlu ditanyakan lagi): tag v2.1.4-alpha.13 ada; GitHub + Maven
terjangkau; original 2.1.3 terpasang; en.json tepat 2.277 key; gate NPU & switch sesuai deskripsi;
provider authority pakai `${applicationId}` (berdampingan aman); Beacon telemetry mati di build lokal;
`cnb.cool` 404 dari device, `cnb.build` OK (sha256 cocok cadangan workspace); resolusi HD+ (probe
builder 720×1600, `get_device_info` 720×1280, tidak berdampak).

Pertanyaan tap-automation (dulu §2 premis «tidak ada otomasi tap») **selesai dengan bukti**: tool ada
di katalog (100 tool, dicek ulang 2026-12-19); sisi baca terbukti; sisi tulis diverifikasi Fase 0 via
satu tap harmless dengan izin user. Protokol Fase 1-3 diperbarui (scan semua layar, sampling berulang).

**Keputusan user (2026-12-19):**

1. Inject **bukan syarat keras**: acceptance Fase 0 = suara ubahan terdengar (speaker/ear-return)
   + inject dibuktikan bila ROM mengizinkan.
2. Bila ROM memblokir inject: **mode pasok-audio dalam-proses bila tersedia**, lalu terdokumentasi;
   fase NPU/tuning tidak bergantung pada inject.
3. Mekanisme log: **patch fork ekspor plain-text ke Downloads** (mekanisme utama) + user menambahkan
   `logcat` ke allowlist host **bila mudah** (bonus: log live, nol diff fork).
4. App target: tidak diisi user; dipilih saat uji inject di Fase 0.


---

## 附录：2026-12-20 修订 — 公开备份分发（知情决定）

Spec §4 原定「不分发版权材料（模型、角色资产）」，§8 风险 8 记录了 ATRI 声音的版权归属。
2026-12-20，用户在被明确告知 GitHub 公开分发 ATRI 模型资产存在被投诉下架的可能、且公开后无法真正「收回」已下载副本之后，**明确选择**将本 fork 仓库改为公开，并把 7 个必需模型（与上游 CNB 公开发布的文件逐字节相同、sha256 一致）存为本仓库 release `models-v1` 资产，作为 CNB 不可用时的备用下载源；同时把该仓库加入 app 的预置模型仓库列表（顺序：官方 CNB 在前，本仓库在后）。

风险接受与缓解：仅限个人 fork 与个人使用场景，README 与 release 说明均标注版权归属（ANIPLEX.EXE/Frontwing）与禁止再分发/商用；完整性由 sha256+大小校验保证。此修订不改变 GPL-3.0 义务：代码仍开源，NOTICE 完整保留（另新增 fork 国际化改造说明）；本仓库不包含用户个人音色（如 Furina 权重从未入仓）。

🔍 后续若权利人投诉或用户改变决定：删除 release `models-v1` 资产并把仓库改回私有即可，app 端预置仓库以 CNB 官方为首，失去备份源不影响主流程。
