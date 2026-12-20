# MicMask ID: Fase 0 (fondasi) + Fase 1 (Bahasa Indonesia) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fork MicMask yang terpasang di Infinix X6857 (Dimensity 7300, Android 16) sebagai app pribadi berbahasa Indonesia, dengan fondasi build + evidence loop (log plain-text) siap untuk Fase 2 (NPU) setelahnya.

**Architecture:** Fork langsung dari upstream `Taocrypt/MicMask` tag `v2.1.4-alpha.13` (Kotlin/Compose, ONNX Runtime). Perubahan fork bersifat surgical: identitas (applicationId/label), satu patch mekanisme log, dan lapisan i18n (id.json + I18n.kt + values-id). Verifikasi via device MCP (install/tap/screenshot/log) + JVM unit test upstream yang tetap hijau.

**Tech Stack:** Kotlin, Jetpack Compose, Gradle (AGP, JDK 17), Android SDK 37, NDK 28.2.13676358 + CMake, ONNX Runtime, LiteRT 2.4.2 (tidak disentuh di plan ini), gh CLI, MCP `phone` (Shizuku).

**Spec:** `/root/workspace/2026-12-19-micmask-id-fork-design.md` (dipindah ke `docs/superpowers/specs/` oleh Task 1). Plan ini disimpan di workspace root dan dipindah ke `docs/superpowers/plans/` oleh Task 1.

## Global Constraints

- Repo: private `danzfadlullah/micmask-id`; base = tag upstream `v2.1.4-alpha.13`; remote `origin` (fork) + `upstream` (Taocrypt/MicMask).
- `applicationId` = `com.danzfadlullah.micmask`; `namespace` TIDAK diubah (`com.taocrypt.micmask`); `app_name` = `MicMask ID`; `versionName` = `2.1.4-id.1`; signing debug; ikon upstream dipertahankan (tidak ada aset baru).
- Build: JDK 17, compileSdk 37, minSdk 26, targetSdk 34, NDK `28.2.13676358`, abi hanya `arm64-v8a`.
- GPL-3.0: LICENSE, NOTICE, dan kredit «参考项目» di halaman About tidak boleh diubah/dihapus.
- Model dan aset berhak cipta TIDAK PERNAH di-commit/push (suara ATRI = ANIPLEX.EXE/Frontwing, personal only).
- Download model in-app hanya dari `https://cnb.build/taocrypt/MicMask` (cnb.cool 404 dari device ini).
- Terjemahan: 2.277 key zh→id; placeholder `{0}{1}...` dipertahankan persis; token teknis tidak diterjemahkan (RMVPE, FCPE, NPU, ONNX, ORT, Shizuku, QNN, LiteRT, NEON, INT8, nama file model, nama produk seperti QQ/WeChat/MicMask, URL); tanpa em dash (U+2014); tanpa karakter Han di nilai (allowlist eksplisit berkomentar saja).
- Operasi device hanya via MCP `phone`; setiap sesi yang menap device butuh izin user dulu; kualitas suara dinilai user (bukan agen).
- Tidak ada klaim performa/kinerja tanpa pengukuran (angka dari log/status app).
- `/data/local/tmp/micmask-models` shared dengan app original (nama sama, isi sama): wajar terjadi, catat di baseline, tidak perlu diisolasi.

## Review Focus

1. String ber-interpolasi `{0}{1}` yang placeholder-nya hilang/berubah di id.json → teks rusak atau crash saat runtime. Dipaku oleh test Task 6 (kesamaan set placeholder per key).
2. Pengguna dengan bahasa sistem id/zh/en mendapat bahasa tampil yang salah setelah patch I18n (regresi «ikuti sistem»). Dipaku oleh test Task 7 (kasus `resolveLangIndex`).
3. Perubahan applicationId merobek provider/permission/flow Shizuku, atau tabrakan dengan app original di device. Dipaku oleh smoke test device Task 4 (launch, izin, download model, start real-time).
4. Teks Indonesia lebih panjang dari Mandarin → truncation/overflow di layar 720px. Dipantau oleh inspeksi screenshot + review user di Task 8 (perbaikan trivial saja; sisanya dilaporkan).
5. Switch NPU Mediatek tidak muncul di MT6878 + Android 16 (sinyal awal Fase 2; bukan blocker Fase 0/1 tapi harus terdokumentasi). Dipaku oleh pencatatan baseline Task 4.

---

### Task 1: Repo fork + dokumentasi

**Files:**
- Create: repo GitHub private `danzfadlullah/micmask-id`
- Create: clone lokal `/root/workspace/micmask-id` (branch `main` di commit tag `v2.1.4-alpha.13`)
- Create: `docs/superpowers/specs/2026-12-19-micmask-id-fork-design.md`, `docs/superpowers/plans/2026-12-19-micmask-id-fase0-fase1-plan.md` (di dalam repo)

**Interfaces:**
- Consumes: nothing (task pertama).
- Produces: repo lokal `/root/workspace/micmask-id` dengan branch `main`, remote `origin` + `upstream`, dan dua dokumen di `docs/superpowers/`. Dipakai semua task setelahnya.

- [ ] **Step 1: Buat repo private kosong**

Run: `gh repo create danzfadlullah/micmask-id --private --description "Fork pribadi MicMask: Bahasa Indonesia + optimasi Dimensity 7300 (GPL-3.0)"`
Expected: repo dibuat, tanpa README/initial commit.

- [ ] **Step 2: Clone upstream pada tag, jadwalkan branch main, push**

```bash
git clone --depth 1 --branch v2.1.4-alpha.13 https://github.com/Taocrypt/MicMask /root/workspace/micmask-id
cd /root/workspace/micmask-id
git switch -c main
git remote set-url origin https://github.com/danzfadlullah/micmask-id.git
git remote add upstream https://github.com/Taocrypt/MicMask.git
git push -u origin main
```

Expected: `main` ter-push ke repo private; commit HEAD = commit tag `v2.1.4-alpha.13`.

- [ ] **Step 3: Salin design doc + plan ke dalam repo, commit, push**

```bash
mkdir -p docs/superpowers/specs docs/superpowers/plans
cp /root/workspace/2026-12-19-micmask-id-fork-design.md docs/superpowers/specs/
cp /root/workspace/2026-12-19-micmask-id-fase0-fase1-plan.md docs/superpowers/plans/
git add docs/superpowers && git commit -m "docs: design spec + implementation plan (Fase 0-1)" && git push
```

- [ ] **Step 4: Verifikasi**

Run: `git ls-remote origin main && git log --oneline -2 && git remote -v`
Expected: `main` ada di origin; log menampilkan commit docs di atas commit tag; remote origin + upstream terdaftar.

---

### Task 2: Toolchain build di server

**Files:**
- Create: `/opt/android-sdk` (cmdline-tools, platform-tools, `platforms;android-37`, NDK `28.2.13676358`, cmake)
- Create: `/root/workspace/micmask-id/local.properties` (berisi `sdk.dir=...`; pastikan tidak ter-commit, cek `.gitignore`)

**Interfaces:**
- Consumes: repo dari Task 1.
- Produces: lingkungan build (JAVA 17 + SDK + NDK + Gradle wrapper jalan) yang dipakai Task 3 dan seterusnya.

- [ ] **Step 1: Pasang JDK 17**

Deteksi distro; Debian/Ubuntu: `apt-get install -y openjdk-17-jdk`. Tanpa apt: unduh Temurin 17 tarball ke `/opt/jdk17`.
Verifikasi: `java -version` menampilkan 17.x. Set `JAVA_HOME` bila perlu.

- [ ] **Step 2: Pasang Android SDK**

Unduh cmdline-tools dari `https://dl.google.com/android/repository/commandlinetools-linux-*.zip` ke `/opt/android-sdk/cmdline-tools/latest/`. Lalu:

```bash
yes | /opt/android-sdk/cmdline-tools/latest/bin/sdkmanager --licenses
/opt/android-sdk/cmdline-tools/latest/bin/sdkmanager "platform-tools" "platforms;android-37" "ndk;28.2.13676358" "cmake;3.31.5"
```

Catatan: build-tools dipasang on-demand bila Gradle memintanya (versi disebut di error).

- [ ] **Step 3: Siapkan repo untuk build**

```bash
cd /root/workspace/micmask-id
echo "sdk.dir=/opt/android-sdk" > local.properties
grep -n "local.properties" .gitignore || echo "PERINGATAN: local.properties tidak di-ignore, jangan di-commit"
./gradlew --version
```

Expected: Gradle wrapper terunduh dan berjalan; `java -version` = 17; `sdkmanager --list_installed` memuat `platforms;android-37` dan NDK.

---

### Task 3: Identitas fork + penyesuaian + build pertama

**Files:**
- Modify: `app/build.gradle.kts` (blok `defaultConfig`: `applicationId`, `versionName`)
- Modify: `app/src/main/res/values/strings.xml` (`app_name`), `app/src/main/res/values-en/strings.xml` (bila ada `app_name`)
- Modify: entry point updater in-app (temukan: `grep -rn "检查更新\|update.json\|releases/latest\|checkUpdate" app/src/main/kotlin/`)
- Test: `./gradlew :app:testDebugUnitTest` (suite JVM upstream, harus tetap hijau)

**Interfaces:**
- Consumes: repo (Task 1) + toolchain (Task 2).
- Produces: `app/build/outputs/apk/debug/app-debug.apk` dengan identitas fork. Dipakai Task 4.

- [ ] **Step 1: Ubah identitas**

Di `app/build.gradle.kts`: `applicationId = "com.danzfadlullah.micmask"` dan `versionName = "2.1.4-id.1"`. `namespace` JANGAN diubah. `versionCode` dibiarkan apa adanya.
Di `values/strings.xml` dan `values-en/strings.xml`: `<string name="app_name">MicMask ID</string>`.

- [ ] **Step 2: Nonaktifkan updater in-app**

Temukan UI entry + logika cek update dengan grep di constraint header. Perubahan minimal: sembunyikan entry UI dan no-op fungsi cek (satu baris early-return + komentar `// fork: updater dinonaktifkan`). Bila ternyata menyentuh lebih dari 2 file kecil, berhenti dan laporkan sebelum lanjut (tidak blocker untuk Fase 0; boleh ditunda dengan dicatat).

- [ ] **Step 3: Build debug**

Run: `./gradlew :app:assembleDebug`
Expected: `BUILD SUCCESSFUL`; first run lama (unduhan AGP/Kotlin + build native NDK/CMake), itu normal.

- [ ] **Step 4: Unit test upstream tetap hijau**

Run: `./gradlew :app:testDebugUnitTest`
Expected: PASS semua (membuktikan perubahan identitas/patch tidak memecah logika existing).

- [ ] **Step 5: Verifikasi identitas APK**

Run: `<build-tools>/aapt dump badging app/build/outputs/apk/debug/app-debug.apk | grep -E "^package:|application-label:|versionName"`
Expected: `package: name='com.danzfadlullah.micmask'`, label `MicMask ID`, `versionName='2.1.4-id.1'`.

- [ ] **Step 6: Commit + push**

```bash
git add -A && git commit -m "feat: identitas fork (applicationId, label, version) + nonaktifkan updater in-app" && git push
```

---

### Task 4: Install ke device, model, dan baseline

**Files:**
- Create: `/root/workspace/micmask-fork-baseline/` (screenshot + catatan; di workspace, BUKAN di repo)

**Interfaces:**
- Consumes: APK dari Task 3; device Infinix X6857 via MCP `phone` (Shizuku aktif); repo model `https://cnb.build/taocrypt/MicMask`.
- Produces: fork terinstall + jalan di device; rekaman baseline (latensi, tier, visibilitas switch NPU, status model). Dipakai Task 5-8 dan menjadi input plan Fase 2.

- [ ] **Step 1: Minta izin user untuk sesi operasi device**

Tap/launch/install pada device user hanya setelah izin eksplisit di sesi itu (constraint global). Catat jawaban untuk seluruh task ini.

- [ ] **Step 2: Transfer APK ke device**

Muat skill `android-device`; gunakan workspace file bridge (aksi save/share) untuk mengirim `app-debug.apk` ke device. Bila bridge tidak mampu: minta user transfer manual (USB/download). Verifikasi file ada di device (`list_downloads`/`search_files`).

- [ ] **Step 3: Install + launch + izin**

`install_apk` (path di device) → `launch_app` `com.danzfadlullah.micmask`. Grant runtime permission via `grant_permission`: `android.permission.RECORD_AUDIO`, `android.permission.POST_NOTIFICATIONS`, `android.permission.READ_MEDIA_AUDIO`. Onboarding/disclaimer: tap oleh agen (dengan izin Step 1) atau user.

- [ ] **Step 4: Verifikasi sisi tulis otomasi UI (satu tap harmless)**

`query_screen` (snapshot) → `tap` elemen netral (mis. tab/ikon non-destruktif) → `query_screen` lagi: tree berubah = sisi tulis berfungsi. Kembali ke posisi awal. Catat hasil di baseline (berhasil/diblok OS).

- [ ] **Step 5: Model via download in-app**

Di app: 设置 → 模型仓库 → tambah repo `https://cnb.build/taocrypt/MicMask` → unduh base (hubert, rmvpe) + voice `atri48` (±380 MB, jaringan user; app memverifikasi sha256 sendiri). Bila download sangat lambat: cadangan, transfer 7 file dari `/root/workspace/micmask-models/` bila bridge menjangkau direktori model app (kemungkinan tidak; kalau ya, letakkan di `Android/data/com.danzfadlullah.micmask/files/models/`).

- [ ] **Step 6: Baseline recording (simpan semua ke `micmask-fork-baseline/`)**

- Screenshot: halaman status model («model ready»), home, settings (kategori 推理后端 / NPU).
- Real-time start (mode speaker/ear-return; TANPA perlu inject): catat baris status: latensi ms, tier terpilih (0,3 vs 0,5), thread, backend (CPU/NEON/NPU). **User mengonfirmasi suara ubahan terdengar** (ya/tidak + catatan subjektif).
- File conversion: user merekam/mengimpor klip pendek → convert → selesai tanpa error; catat waktu.
- Apakah switch NPU Mediatek (vocoder/HuBERT/pitch) terlihat di UI device ini? Ya/tidak (sinyal awal Fase 2; Review Focus #5).
- Ekspor log ZIP pertama (belum plain-text; hanya memastikan jalur ekspor berfungsi).

- [ ] **Step 7: Simpan catatan baseline (workspace, bukan repo)**

Tidak ada perubahan kode, tidak ada commit. Task selesai ketika screenshot + angka baseline tersimpan di `micmask-fork-baseline/` dan user mengonfirmasi suara ubahan terdengar.

---

### Task 5: Patch ekspor log plain-text

**Files:**
- Create: `app/src/main/kotlin/com/taocrypt/micmask/LogPlainExport.kt`
- Create: `app/src/test/kotlin/com/taocrypt/micmask/LogPlainExportTest.kt`
- Modify: alur ekspor log yang ada (temukan: `grep -rn "导出\|ZipOutputStream\|\.zip" app/src/main/kotlin/com/taocrypt/micmask/Log.kt app/src/main/kotlin/com/taocrypt/micmask/LogExportCheck.kt app/src/main/kotlin/com/taocrypt/micmask/MainViewModel.kt`)

**Interfaces:**
- Consumes: struktur log session di `filesDir/logs` (ditemukan saat discovery Step 1).
- Produces: `object LogPlainExport { fun writePlainTextExport(srcDir: File, dstDir: File): List<File> }` menyalin setiap file log session menjadi `<nama>.log` plain UTF-8 di `dstDir`. Dipakai semua task/iterasi yang butuh log terbaca (Task 8, Fase 2-3 afterwards).

- [ ] **Step 1: Discovery**

Baca `Log.kt` + `LogExportCheck.kt`: di mana file log session ditulis, bagaimana ZIP ekspor dibentuk, ke mana tujuan (Downloads/MicMask), nama filenya. Catat seam murni (tanpa Context/Compose) untuk helper.

- [ ] **Step 2: Tulis test yang gagal**

`LogPlainExportTest.kt` (JVM, pola test upstream): buat direktori temp berisi 2 file log session fiktif; panggil `LogPlainExport.writePlainTextExport(src, dst)`; assert: mengembalikan 2 file, masing-masing berisi baris yang sama persis dengan sumber (UTF-8), nama berakhiran `.log`.
Run: `./gradlew :app:testDebugUnitTest --tests "*LogPlainExportTest*"` → Expected: FAIL (helper belum ada).

- [ ] **Step 3: Implementasi**

`LogPlainExport.kt`: fungsi murni di atas (copy file log → `<stem>.log` di dst; tanpa dependensi Android). Wire ke alur ekspor existing: setelah ZIP ditulis, panggil helper dengan src = direktori log session, dst = folder ekspor yang sama (Downloads/MicMask), sehingga ZIP dan plain-text hidup berdampingan.

- [ ] **Step 4: Test hijau + build**

Run: `./gradlew :app:testDebugUnitTest` → Expected: PASS semua. Lalu `./gradlew :app:assembleDebug` → BUILD SUCCESSFUL.

- [ ] **Step 5: Verifikasi di device**

`install_apk` APK baru → (dengan izin user) trigger ekspor log dari UI app → MCP `search_files`/`list_downloads` di `Downloads/MicMask` menemukan `.log` baru → `read_file` menampilkan teks plain (bukan binary), memuat minimal satu baris log session.

- [ ] **Step 6: Commit + push**

```bash
git add -A && git commit -m "feat: ekspor log plain-text berdampingan dengan ZIP (evidence loop)" && git push
```

---

### Task 6: id.json (2.277 key zh→id)

**Files:**
- Create: `app/src/main/assets/i18n/id.json`
- Test: `app/src/test/kotlin/com/taocrypt/micmask/I18nIdJsonTest.kt`

**Interfaces:**
- Consumes: `assets/i18n/en.json` (2.277 key; key = string Mandarin, nilai = Inggris) sebagai daftar key + rujukan makna.
- Produces: `assets/i18n/id.json` (key identik en.json, nilai Indonesia). Dipakai Task 7 (dimuat I18n).

- [ ] **Step 1: Tulis test yang gagal**

`I18nIdJsonTest.kt` (JVM; baca file relatif modul: `src/main/assets/i18n/id.json` dan `en.json`):
- id.json parse sebagai JSON objek;
- set key SAMA PERSIS dengan en.json (2.277, tanpa ekstra/kurang);
- semua nilai string non-empty;
- per key: set placeholder `{0}...{n}` pada nilai id == set placeholder pada key Mandarin;
- tidak ada nilai yang mengandung karakter Han (`\p{IsHan}`), kecuali allowlist eksplisit berkomentar di test (default: kosong);
- tidak ada nilai yang mengandung U+2014 (em dash).
Run: `./gradlew :app:testDebugUnitTest --tests "*I18nIdJsonTest*"` → Expected: FAIL (file belum ada).

- [ ] **Step 2: Generate id.json per batch ±250 key**

Terjemahkan seluruh key zh→id (bukan dari en.json mentah; en.json hanya rujukan makna). Aturan (constraint global): placeholder persis; token teknis tidak diterjemahkan; register UI pendek/lugas/sopan; konsisten; tanpa em dash; tanpa Han.
Bangun glossary di batch pertama dan pakai ulang di batch berikutnya. Glossary minimum (awal, boleh disempurnakan saat review user): 变声→ubah suara; 音色→suara; 音高→nada; 检索→pencarian; 模型仓库→repositori model; 实时→real-time; 注入→inject; 悬浮窗→jendela melayang; 基频→frekuensi dasar; 分块→blok.
Boleh memakai subagent untuk batch terisolasi, asalkan test Step 4 menjadi gerbang akhir (kualitas seragam).

- [ ] **Step 3: Isi file**

Tulis hasil batch ke `app/src/main/assets/i18n/id.json` (UTF-8, format sama dengan en.json).

- [ ] **Step 4: Test hijau**

Run: `./gradlew :app:testDebugUnitTest --tests "*I18nIdJsonTest*"` → Expected: PASS (set key, placeholder, tanpa Han, tanpa em dash).

- [ ] **Step 5: Review istilah oleh user**

Tampilkan ke user: glossary + ±30 sampel terjemahan dari layar penting (dialog import model, status real-time, settings repo). Terapkan koreksi user → ulangi Step 4 → PASS.

- [ ] **Step 6: Commit + push**

```bash
git add -A && git commit -m "feat(i18n): tabel terjemahan Indonesia (2277 key) + test konsistensi" && git push
```

---

### Task 7: Wiring I18n (lang=3, follow-system, values-id, picker)

**Files:**
- Modify: `app/src/main/kotlin/com/taocrypt/micmask/I18n.kt`
- Create: `app/src/main/res/values-id/strings.xml`, `app/src/main/res/values-id/crash.xml`
- Modify: UI settings yang merender opsi bahasa (temukan: `grep -rn "I18n.set\|简体中文\|English" app/src/main/kotlin/com/taocrypt/micmask/ui2/`)
- Test: `app/src/test/kotlin/com/taocrypt/micmask/I18nLangTest.kt`

**Interfaces:**
- Consumes: `assets/i18n/id.json` (Task 6).
- Produces: `I18n.resolveLangIndex(setting: Int, systemLang: String): Int` (internal, murni: 1=zh, 2=en, 3=id) + state `I18n.indonesian` + opsi picker lang=3 + `values-id/`. Dipakai Task 8.

- [ ] **Step 1: Tulis test yang gagal untuk resolveLangIndex**

`I18nLangTest.kt` (JVM murni): kasus `(0,"id")→3`, `(0,"zh")→1`, `(0,"en")→2`, `(0,"xx")→2`, `(1,"id")→1`, `(2,"id")→2`, `(3,"zh")→3`.
Run: `./gradlew :app:testDebugUnitTest --tests "*I18nLangTest*"` → Expected: FAIL (fungsi belum ada).

- [ ] **Step 2: Implementasi di I18n.kt**

- Tambah `resolveLangIndex` murni sesuai tabel test; `apply(v)` memakainya (menggantikan blok `when` existing).
- Muat map `id` dari `assets/i18n/id.json` (pola sama dengan `en`, lazy + runCatching + log warning bila gagal).
- `tr(zh, ...)`: index efektif 3 → `id[zh] ?: en[zh] ?: zh`; index 2 → `en[zh] ?: zh`; index 1 → `zh` (perilaku existing).
- Tambah `var indonesian by mutableStateOf(false)`; `english` tetap benar hanya untuk en (API lama tidak berubah). Audit pemakai `I18n.english`/`.english` via grep: bila maknanya «bukan Mandarin» (mis. pilihan font/layout), ubah menjadi `english || indonesian`; bila maknanya spesifik Inggris, biarkan. Catat temuan audit di commit message.
- Picker bahasa: tambah opsi «Bahasa Indonesia» (nilai 3) di samping opsi existing; label opsi dilokalkan (zh/EN/ID).

- [ ] **Step 3: values-id/**

Salin `values-en/strings.xml` + `values-en/crash.xml` → `values-id/`, terjemahkan nilainya ke Indonesia; `app_name` tetap «MicMask ID» di semua locale.

- [ ] **Step 4: Test hijau + build penuh**

Run: `./gradlew :app:testDebugUnitTest` → PASS semua. Run: `./gradlew :app:assembleDebug` → BUILD SUCCESSFUL.

- [ ] **Step 5: Commit + push**

```bash
git add -A && git commit -m "feat(i18n): wiring Bahasa Indonesia (lang=3, follow-system, values-id, picker)" && git push
```

---

### Task 8: Verifikasi device Bahasa Indonesia + regression

**Files:**
- Create: `micmask-fork-baseline/id-ui/` (screenshot + laporan scan; workspace, bukan repo)

**Interfaces:**
- Consumes: APK Task 7 (id.json + wiring), device MCP, izin user untuk tap.
- Produces: laporan verifikasi (scan CJK nol di alur utama, screenshot, catatan overflow, sign-off istilah user, regression real-time + file conversion). Menutup Plan ini dan menjadi gerbang penulisan plan Fase 2.

- [ ] **Step 1: Install build terbaru**

`install_apk` + `force_stop_app` lalu `launch_app` (dengan izin user). Set bahasa: navigasi settings → bahasa → «Bahasa Indonesia» via tap (izin user) atau minta user memilih.

- [ ] **Step 2: Scan otomatis layar utama**

Daftar layar: 4 tab home; halaman AI 变声 + panel 高级; settings root + 外观 + 模型仓库 + 运行模式 + 其他; dialog import model; halaman log; halaman about; halaman TTS; halaman file conversion.
Per layar: `query_screen` → assert nol karakter `[\u4e00-\u9fff]` pada teks node; `capture_screen_quiet` → simpan ke `micmask-fork-baseline/id-ui/`. Kumpulkan daftar pelanggaran (layar + teks) dan string Latin yang mencurigakan (kemungkinan bocor en) untuk review user.

- [ ] **Step 3: Inspeksi overflow (Review Focus #4)**

Baca screenshot di lebar 720px: cari teks terpotong/terclip/tumpang tindih. Yang trivial (wrapping/panjang label) perbaiki langsung di Compose + rebuild + verifikasi ulang layar itu. Yang struktural: laporkan ke user, jangan diam-diam ubah layout.

- [ ] **Step 4: Review istilah user**

Tampilkan 3-5 screenshot layar kunci; user OK atau koreksi; terapkan koreksi → rebuild → verifikasi layar terdampak (ulangi Step 2 untuk layar itu).

- [ ] **Step 5: Regression fungsional**

- Model masih «ready» (screenshot status).
- Real-time start (speaker/ear-return): user mengonfirmasi suara terdengar; catat latensi status.
- File conversion klip pendek: selesai tanpa error.
- Log plain-text masih berfungsi (ekspor sekali, `read_file` berhasil).

- [ ] **Step 6: Tutup plan**

Commit perbaikan terakhir (bila ada) + push. Tulis ringkasan acceptance terhadap design doc §6 Fase 0 + Fase 1 di `micmask-fork-baseline/` (screenshot, angka, status tiap kriteria). Laporkan ke user: plan selesai; Fase 2 (NPU MT6878) siap direncanakan dengan baseline di tangan.

---

## Setelah plan ini (di luar scope)

Plan Fase 2 (NPU di MT6878) dan Fase 3 (tuning mid-range) ditulis setelah Task 4-8 selesai, karena langkahnya ditentukan temuan hardware (visibilitas switch NPU, hasil kompilasi LiteRT di APU 655, angka baseline). Menulisnya sekarang berarti menebak.

---

## Addendum (20 Des 2026): UI overhaul — tone, layout, peringatan eksperimental

Keputusan user: penulisan ulang **seluruh** bahasa dengan nada “kamu” yang humanis; popup
peringatan **setiap kali** mengaktifkan fitur eksperimental (berisi apa yang terjadi + pro/contra,
opsi “jangan tampilkan lagi” per fitur). Task 8 asli (verifikasi device) digabung ke Task 11:
bukti parsial sudah diterima (UI Indonesia tampil; bug overflow tab/chip/banner + nama preset SFX
dalam huruf China menjadi input Task 9).

### Task 9: Tone rewrite (semua string) + perbaikan layout

**Files:**
- Modify: `app/src/main/assets/i18n/id.json` (2277 key, nilai ditulis ulang)
- Modify: `app/src/main/kotlin/com/taocrypt/micmask/ui2/V2App.kt` (ModeSwitch label ID pendek; HoldToRecord wrap 2 baris + padding; chip text wrap)
- Create: `app/src/main/kotlin/com/taocrypt/micmask/PresetSfxNames.kt` (peta nama preset SFX zh→id untuk tampilan)
- Create: `app/src/test/kotlin/com/taocrypt/micmask/PresetSfxNamesTest.kt`
- Modify: pemakai nama preset SFX di UI Sounds (tampilan saja; nama file/data tidak berubah)

**Interfaces:**
- Consumes: id.json Task 6 (kerangka key + placeholder).
- Produces: id.json v2 hangat (sapaan “kamu”, label pendek) + layout tidak overflow di 720px.

Steps:
1. RED: `PresetSfxNames` belum ada (test gagal compile di CI); gate data: nilai id mengandung “Anda” → dianggap gagal review (cek lokal sebelum merge).
2. Rewrite per batch ±285 key oleh subagent paralel dengan glossary v2 (kamu, label pendek, istilah: 音量增益→Volume suara, 后期效果→Efek tambahan, 未运行→Belum aktif, preset chip pendek: 男变女→Pria→Wanita dst.), merge, validasi: test I18nIdJsonTest + nol “Anda” + istilah kunci hadir.
3. Layout: ModeSwitch cabang Indonesia `listOf("AI","Dasar","Virtual")`; HoldToRecord `maxLines=2, textAlign=Center, padding horizontal`; PresetBar Chip `maxLines=2`.
4. PresetSfxNames: peta 9 preset (大笑→Tawa terbahak, 鼓掌→Tepuk tangan, 欢呼→Sorak sorai, 唏嘘→Desahan, 哇哦→Wow, 叮→Ding, 失败→Gagal, 冷笑话→Lelucon kering, 乌鸦→Gagak) + 常用音效→Efek suara umum; hanya untuk tampilan saat bahasa Indonesia.
5. CI hijau (build + semua unit test). Commit data + kode.

### Task 10: Popup peringatan fitur eksperimental

**Files:**
- Create: `app/src/main/kotlin/com/taocrypt/micmask/ui2/ExperimentalWarnings.kt` (data per fitur + dialog + guard)
- Modify: `app/src/main/kotlin/com/taocrypt/micmask/ui2/V2App.kt` (hook: NR input/output, metode envelope, phase lock, pelindung frasa pertama, fused NEON, toggle HuBERT/pitch NPU, chip vocoder NPU, chip scheduling mode)
- Modify: `app/src/main/assets/i18n/en.json` + `id.json` (key baru teks peringatan, zh literal di kode)
- Modify: `app/src/test/kotlin/com/taocrypt/micmask/I18nIdJsonTest.kt` (2277 → ≥2277)

**Interfaces:**
- Consumes: pola dialog `WindowDialog` existing; prefs “exp_warn”.
- Produces: `ExperimentalGuard` — `guard(key, incoming: Boolean, apply: () -> Unit)`: true bila boleh lanjut; bila tidak, dialog tampil, apply dipanggil saat user menekan Aktifkan.

Steps:
1. RED: test hitung key en.json = 2277 gagal setelah key baru ditambah (perbarui ke ≥2277 dengan pesan jelas) — urutan: tambahkan key+en+id dulu, test diperbarui di commit yang sama.
2. Implementasi dialog: judul fitur, “Yang terjadi”, daftar “Kelebihan”, daftar “Kekurangan”, checkbox “Jangan tampilkan lagi untuk fitur ini”, tombol [Batal] [Aktifkan]. Pilihan diingat per fitur (SharedPreferences “exp_warn”).
3. Hook semua titik di atas; CI hijau.

### Task 11: Verifikasi device gabungan + penutupan Fase 0–1

1. Install APK terbaru (signature stabil — update langsung).
2. Screenshot: Voice AI (+Advanced terbuka), Sounds, File Voice Changing, Logs, About, Settings (Run mode 2 opsi), TTS.
3. Cek: nol bocor zh/en di alur utama, nol teks terpotong di 720px, popup eksperimental muncul saat mengaktifkan NR (screenshot dialog).
4. Regression: live start + hold preview (suara berubah), file conversion 1×, ekspor log → .log plain-text ada di Download/MicMask.
5. Ringkasan penerimaan vs design doc §6 ditulis ke `micmask-fork-baseline/`; Fase 0–1 ditutup; lanjut perencanaan Fase 2 (NPU, fokus HuBERT NPU yang tidak tersedia).

### Task 14: Wizard first-run (unduh model esensial + benchmark otomatis), 20 Des 2026

Keputusan user: wizard saat startup pertama mengunduh model-model esensial, lalu langsung
menjalankan benchmark bawaan app dan menerapkan pengaturan optimal (tier/vokoder/utas) untuk
perangkat pengguna, sebelum dipakai pertama kali.

**Files:**
- Create: `app/src/main/kotlin/com/taocrypt/micmask/EssentialWizard.kt` (keputusan tampil murni: belum siap && belum pernah ditampilkan)
- Create: `app/src/test/kotlin/com/taocrypt/micmask/EssentialWizardTest.kt`
- Modify: `MainViewModel.kt` (state `essentialWizard`, `wizardPhase` 0=intro 1=unduh 2=bench 3=selesai; `downloadEssentialModels()` orkestrasi unduh atri48+base lalu sentence model dengan progres gabungan; lalu `runLiveBench()` dan tunggu `liveBenching`/`benchTuning` selesai (timeout 300s); `dismissEssentialWizard()` / `finishEssentialWizard()` menulis pref `essential_wizard_done`; inisialisasi flag dari ModelStore.status + pref)
- Modify: `ui2/V2App.kt` (dialog wizard sesudah consent dialog: intro+ukuran, progres unduh nyata (dlProgress/dlName), tahap benchmark (liveMsg), ringkasan selesai (liveBench ter-lokalisasi BenchLocalizer), tombol Lewati/Nanti; dialog bench mandiri ditekan selama wizard aktif dan dibersihkan saat selesai)
- Modify: `assets/i18n/en.json` + `id.json` (key baru teks wizard)

Steps:
1. RED: EssentialWizardTest (shouldShow cases) gagal compile di CI.
2. Implementasi orkestrasi + UI + key; CI hijau (build + semua unit test, termasuk konsistensi i18n).
3. Verifikasi device digabung Task 11: fresh install → wizard muncul setelah consent → unduh → benchmark → ringkasan → Selesai; jalankan ulang app, wizard tidak muncul lagi.
- Tambahan (20 Des): tombol di Pengaturan → Tampilan, di bawah pilihan bahasa
  ("Jalankan panduan awal lagi") untuk membuka wizard yang sama kapan pun
  (`openEssentialWizard()` me-reset fase ke intro; unduh bersifat idempotent — hanya
  yang kurang yang diambil; benchmark selalu dijalankan ulang dan diterapkan).
  Verifikasi Task 11 menyertakan membuka wizard dari Pengaturan.

### Task 15: Cover lagu (pisah vokal on-device → ubah suara → campur), 20 Des 2026

Keputusan user: alur otomatis di HP — masukkan lagu (impor lokal; YouTube langsung = fase lanjutan),
app memisahkan vokal (MDX-Net), mengubah vokal (engine file VC existing), mencampur dengan
instrumental hasil separasi, ekspor WAV. Progres nyata per tahap; estimasi waktu adaptif +
peringatan perangkat lemah sebelum mulai.

Model separasi: `Kim_Vocal_2.onnx` (UVR MDX-Net, mirror HF `aaatmy/uvr-mdx-net-onnx`, MIT —
kredit Anjok07/aufr33 UVR + KimberleyJensen; arsitektur kuielab MIT). 66.759.214 byte,
sha256 `ce74ef3b6a6024ce44211a07be9cf8bc6d87728cc852a68ab34eb8e58cde9c8b`.
Parameter: sr 44100 stereo, n_fft 7680, hop 1024, dim_f 3072, dim_t 256, compensate 1.009,
input `[1,4,3072,256]`. Diunduh app langsung dari HF resolve URL + verifikasi sha256
(fork tidak mendistribusikan ulang weights; kredit ditambah di NOTICE.md fork).

Steps:
1. 15a FFT/STFT murni (`MdxStft.kt`): FFT mixed-radix 7680 (2^9·3·5), STFT center reflect-pad
   Hann periodic, iSTFT WOLA. Test JVM: roundtrip identitas, framing 256 frame/chunk.
2. 15b `MdxSeparator`: plan chunk UVR (chunk=hop*(dim_t-1), trim=n_fft/2, overlap 0.25,
   zero 3 bin pertama, window hanning + divider, instrumental = mix − vokal*compensate),
   progres per chunk + callback untuk chunk pertama (estimasi). Test: model identitas →
   output ≈ input; plan math.
3. 15c Pipeline di VM: decode stereo 44.1k → separasi → mono 16k → engine file VC existing →
   resample 48k→44.1k vokal hasil → campur (gain vokal/instrumental, soft-clip, peak 0.95) →
   WAV ekspor. Downloader model cover (progres + sha256) ke filesDir/cover/.
4. 15d UI: kartu "Cover lagu" di halaman Voice; halaman: impor lagu, info durasi,
   dialog estimasi/peringatan (core/RAM/durasi), progres 3 tahap nyata, slider gain,
   putar hasil, simpan WAV, bagikan.
5. 15e Key en/id baru + NOTICE fork (kredit model). CI hijau tiap sub-step.
6. Verifikasi device (user): lagu sampel 30 dtk dulu (waktu + kualitas pisah), lalu lagu penuh.
- Ekspor hasil cover (15c/15d): dua opsi — **WAV lossless** (44.1k stereo 16-bit) dan
  **MP3 320 kbps** (MediaCodec `audio/mpeg`, frame mentah tanpa muxer; bila encoder MP3
  tidak tersedia di perangkat, tampilkan pesan dan arahkan ke WAV). Nama file
  `cover_<suara>_<waktu>.wav/.mp3` di folder output app + salin ke Music.
- Amendemen (20 Des): bila model sudah tersedia dari install sebelumnya, wizard tetap muncul
  tetapi **langsung ke tahap Benchmark** (tahap unduh dilewati) dengan pemberitahuan
  "model sudah terunduh, aman". Semantik: `shouldShow = !doneBefore` (kesiapan model tidak
  lagi menyembunyikan wizard); `initialPhase = ready ? 2 (bench) : 0 (unduh)`. Membuka wizard
  dari Pengaturan berperilaku sama. Benchmark langsung dijalankan saat wizard dibuka di fase 2.
- Task 16 (20 Des): gerbang izin startup wajib (Shizuku/ROOT) + wizard halaman penuh terpisah dari UI utama (sebelum UI utama; sesudah consent). Wizard hanya tampil setelah izin terpenuhi; benchmark tidak pernah jalan tanpa izin. Benclocalizer dilengkapi fragmen hasil kalibrasi RvcTuner + startup report.
- Task 17 (20 Des): perbaikan UX wizard & deteksi perangkat dari screenshot user:
  - Perbaikan overlap status bar (`statusBarsPadding` + `navigationBarsPadding`) & teks/tombol wizard + gate izin diletakkan di tengah layar penuh.
  - Progress bar benchmark nyata (`BenchmarkProgress` dari `RvcTuning` -> `InjectorService.status()` field `cal=` -> `MicInjector.calStatus()` -> `MainViewModel.awaitWizardBench()`), plus progress bar pada jalur `runLiveBench()` non-PR3.
  - `DeviceProfile`: deteksi SoC/vendor/CPU cores/big cores/RAM/fp16/Android, ditampilkan di wizard, dan jadi fallback pengaturan aman jika benchmark dilewati atau tanpa pemenang (saat kalibrasi PR #3 menang, cache profil shell tetap jadi acuan tanpa menimpa cacheKey).
- Task 18 (20 Des): optimasi latensi + perbaikan cover + preset wizard dari screenshot user (Tier Pro 250ms overload: latensi 4647ms, antre mixer 5020ms, RTF 0.88x):
  - Preset lengkap Latensi/Seimbang/Kualitas di wizard fase selesai (`DeviceProfile.Preset` + `mergeForPreset`): preset menerapkan tier/vocoder/utas/pin + lanjutan (sched/backlog/ADPF/NPU-grey) + eksperimental (HuBERT NPU, fused NEON, FCPE bila siap, phaseLock, index/protect/gate). Bila benchmark PR #3 menang & memenuhi target, inti cache dipertahankan; bila di bawah target ("仍未达标") atau tanpa pemenang, preset mengganti inti penuh (Latensi tidak memaksa Tier Pro 0.25s di MT6878).
  - Bug cover: `pickCoverSong` kini langsung menampilkan nama+durasi (probe) + state `coverImporting`/`coverReady` dengan indikator & tombol nonaktif yang jelas; error impor selalu tampil. Akar lambatnya impor: `Resampler` Kaiser menghitung ulang sinc+BesselI0(beta) di setiap tap — diganti tabel multi-fasa (ekuivalen numerik, diverifikasi Python maxdiff <2e-12 untuk 6 pasangan rate).
- Task 19 (20 Des): benchmark wizard menjalankan SETIAP preset secara berurutan (Seimbang → Latensi rendah → Kualitas tinggi) pada jalur PR #3: tiap giliran menerapkan rekomendasi preset itu dulu lalu kalibrasi, sehingga profil cache shell tersimpan di bawah kunci RvcCalSettings masing-masing preset dan tidak tumpang tindih. Progress wizard = (indeks preset + progres kalibrasi)/3 dengan label preset aktif. Memilih preset di halaman selesai kini menerapkan preset penuh apa adanya pada jalur ini; jalur non-PR #3 tetap benchmark tunggal + mergeForPreset. Dilewati di tengah -> stopWizardBench membatalkan loop, preset yang belum terkalibrasi jatuh ke rekomendasi perangkat. Unit test baru: identitas cache ketiga preset harus berbeda.
- Task 20 (20 Des, dari log test.zip user): benchmark wizard diganti total — log membuktikan loop per-preset Task 19 memakan ±9,5 menit (18:00:36→18:10:18) dan ketiga preset berakhir tanpa pemenang ("没有配置同时通过"). Kini wizard hanya menguji jalur vokoder ORT/NEON/NPU via liveBench per jalur (tier=0, voc=1/2/3), menampilkan ms sintesis tiap jalur + label rekomendasi (tercepat, aturan >5% vs ORT seperti engine), pilihan jalur oleh pengguna sendiri (applyWizardPath hanya mengubah ai_vocoder; jalur unavailable nonaktif). Preset Seimbang/Latensi/Kualitas beserta applyRecommendation/mergeForPreset di VM dihapus; DeviceProfile diperkecil perannya menjadi deteksi+ringkasan saja di wizard. Temuan log HuBERT NPU: graf 360MB/538 ops lolos tulis+kompilasi (29s) dan trial-run 150ms, tetapi output NPU NaN pada ketiga sampel -> cosine NaN < 0.95 -> ditandai tidak tersedia; tiap percobaan ulang menghabiskan kompilasi ±35s lagi. Bedah perbaikan HuBERT menyusul sebagai tugas terpisah.
- Task 21 (20 Des, bug dari device): pilih NPU di wizard tidak tersimpan (Pengaturan tetap "Otomatis"). Penyebab: runWizardPathProbe mengisi wizardPathChoice = rec, sehingga chip tampak terpilih padahal applyWizardPath (penulis ai_vocoder) belum pernah dipanggil. Perbaikan: tidak ada pra-pemilihan (wizardPathChoice = 0), chip hanya menyala setelah diketuk, dan tombol Selesai nonaktif sampai pengguna memilih (WizardPathProbe.canFinish; tetap boleh selesai bila tidak ada jalur terukur, mis. tes dilewati). Data device: ORT 344ms, NEON 369ms, NPU 232ms (rekomendasi NPU) — jalur NPU vokoder MediaTek memang bekerja.
