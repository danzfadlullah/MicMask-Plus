package com.taocrypt.micmask

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/**
 * fork: deteksi perangkat nyata (CPU, SoC, RAM, dukungan fp16) untuk ditampilkan di wizard
 * dan menentukan fallback pengaturan aman saat benchmark dilewati atau tidak menghasilkan pemenang.
 * Saat RvcTuner.calibrate() berhasil menemukan pemenang, profil cache shell tetap menjadi acuan
 * utama (jangan timpa prefs yang ikut cacheKey RvcTuner).
 */
object DeviceProfile {
    data class Spec(
        val manufacturer: String,
        val model: String,
        val socModel: String,
        val vendor: Vendor,
        val cores: Int,
        val bigCores: Int,
        val totalRamMb: Long,
        val fp16: Boolean,
        val androidRelease: String,
    )

    enum class Vendor { MEDIATEK, QUALCOMM, OTHER }

    enum class Preset { BALANCED, LATENCY, QUALITY }

    data class Recommendation(
        /** 0 = otomatis, 1 = standar 0.3s, 2 = hemat daya 0.5s, 3 = pro 0.25s */
        val tier: Int,
        /** "auto" / "ort" / "neon16" / "npu" */
        val vocoder: String,
        val pinBigCores: Boolean,
        val featThreads: Int,
        val synThreads: Int,
        /** RvcSched: 0 = auto, 1 = A27, 2 = PR3 */
        val schedMode: Int = RvcSched.AUTO,
        /** RvcBacklog: 0 = off, 1 = 1.5 blok, 2 = 3 blok */
        val backlogMode: Int = RvcBacklog.CAP_3,
        val adpfTight: Boolean = true,
        val npuGreyNeon: Boolean = true,
        val hubertNpu: Boolean = false,
        val fusedNeon: Boolean = false,
        val indexRate: Float = 0.3f,
        val protect: Float = 0.33f,
        val gateDb: Float = LiveRvc.GATE_DB,
        val phaseLock: Boolean = false,
        val useFcpeIfReady: Boolean = false,
        val preset: Preset = Preset.BALANCED,
    )

    fun detect(ctx: Context): Spec {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val ramMb = runCatching {
            val mi = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(mi)
            mi.totalMem / (1024L * 1024L)
        }.getOrDefault(0L)
        val socRaw = if (Build.VERSION.SDK_INT >= 31) {
            runCatching { Build.SOC_MODEL }.getOrNull().orEmpty()
                .takeIf { it.isNotBlank() && it != Build.UNKNOWN }
                ?: Build.HARDWARE
        } else {
            Build.HARDWARE
        }
        val vendor = when {
            CpuPin.mediaTek -> Vendor.MEDIATEK
            CpuPin.qualcomm -> Vendor.QUALCOMM
            else -> Vendor.OTHER
        }
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val big = runCatching { CpuPin.bigCores().size }.getOrDefault(0)
        val fp16 = runCatching { NeonVocoder.fp16Supported() }.getOrDefault(false)
        return Spec(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            socModel = socRaw.orEmpty(),
            vendor = vendor,
            cores = cores,
            bigCores = big,
            totalRamMb = ramMb,
            fp16 = fp16,
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
        )
    }

    /**
     * Rekomendasi profil lengkap (dasar + lanjutan + eksperimental) berdasarkan kelas perangkat
     * dan preset pilihan pengguna ([Preset.LATENCY], [Preset.BALANCED], [Preset.QUALITY]).
     *
     * Catatan penting untuk MT6878 / Dimensity kelas menengah (dari uji nyata 20 Des):
     * - Tier pro (0.25s) memicu antre input >40 detik karena Fitur+Sintesis melebihi budget 250ms.
     * - Untuk preset Latensi, pakai blok 300ms/auto + backlog 1.5 blok + ADPF tight + fused NEON
     *   (bila fp16 didukung) + index lebih rendah agar beban rendah dan antrean tidak menumpuk.
     * - Untuk preset Kualitas, pakai tier otomatis + NEON fp16 (lebih dekat ke fp32) + index 0.45
     *   + backlog 3 blok (kompres senyap dulu sebelum buang suara) + phaseLock opsional.
     *
     * NPU: jalur NPU (HuBERT/RMVPE) TIDAK diukur kalibrasi PR #3 — configureTrial memaksa
     * vokoder ORT/NEON dan hubWant=false selama trial. NPU fitur dicoba engine saat live load
     * bila pref ai_hubert_npu aktif, dengan verifikasi vs CPU dan fallback otomatis ke CPU bila
     * tidak tersedia/gagal (di MT6878: HuBERT NPU tidak tersedia, RMVPE pitch NPU jalan).
     * Karena itu preset Latensi/Seimbang pada perangkat kuat MediaTek/Qualcomm menyalakan
     * hubertNpu (bit ini ikut identitas cache, jadi profil per preset tetap terpisah);
     * preset Kualitas sengaja tetap CPU deterministik. Vokoder NPU (synth) tidak bisa
     * dibenchmark PR #3 (backend profil hanya ORT/NEON) — tetap manual via Pengaturan>
     * Lanjutan, dan di Dimensity hanya aktif bila vokoder disetel "NPU" (auto tidak mencoba).
     */
    fun recommend(
        spec: Spec,
        preset: Preset = Preset.BALANCED,
        fcpeReady: Boolean = false,
    ): Recommendation {
        val ramGb = spec.totalRamMb / 1024L
        val strong = spec.cores >= 8 && (spec.totalRamMb == 0L || ramGb >= 6L)
        val weak = spec.cores <= 4 || (spec.totalRamMb in 1L..3583L)
        val isMtk = spec.vendor == Vendor.MEDIATEK
        val isQcom = spec.vendor == Vendor.QUALCOMM
        val pr3 = isMtk
        val schedMode = if (isMtk) RvcSched.PR3 else RvcSched.AUTO
        val pin = spec.bigCores >= 2
        val feat = when {
            spec.bigCores >= 4 -> 3
            spec.cores >= 6 -> 2
            else -> 2
        }
        val syn = when {
            spec.bigCores >= 4 -> 4
            spec.cores >= 6 -> 3
            else -> 2
        }
        val defaultVoc = when {
            spec.fp16 -> "neon16"
            strong && isMtk -> "auto"
            else -> "auto"
        }
        return when (preset) {
            Preset.LATENCY -> Recommendation(
                tier = if (weak) 2 else 0, // jangan paksa Pro 0.25s agar tidak overload antrean
                vocoder = if (isMtk && strong && spec.fp16) "neon16" else defaultVoc,
                pinBigCores = pin,
                featThreads = if (isMtk && spec.bigCores >= 4) 3 else feat,
                synThreads = if (isMtk && spec.bigCores >= 4) 3 else syn,
                schedMode = schedMode,
                backlogMode = RvcBacklog.CAP_1_5,
                adpfTight = true,
                npuGreyNeon = true,
                hubertNpu = (isMtk || isQcom) && strong,
                fusedNeon = spec.fp16,
                indexRate = 0.0f,
                protect = 0.5f,
                gateDb = -55f,
                phaseLock = false,
                useFcpeIfReady = fcpeReady,
                preset = Preset.LATENCY,
            )
            Preset.QUALITY -> Recommendation(
                tier = if (weak) 2 else 0,
                vocoder = if (spec.fp16) "neon16" else "auto",
                pinBigCores = pin,
                featThreads = feat,
                synThreads = syn,
                schedMode = schedMode,
                backlogMode = if (pr3) RvcBacklog.CAP_3 else RvcBacklog.CAP_3,
                adpfTight = pr3,
                npuGreyNeon = true,
                hubertNpu = false,
                fusedNeon = false,
                indexRate = 0.45f,
                protect = 0.33f,
                gateDb = LiveRvc.GATE_DB,
                phaseLock = strong,
                useFcpeIfReady = false,
                preset = Preset.QUALITY,
            )
            Preset.BALANCED -> Recommendation(
                tier = if (weak) 2 else 0,
                vocoder = if (strong && isMtk) "auto" else defaultVoc,
                pinBigCores = pin,
                featThreads = feat,
                synThreads = syn,
                schedMode = schedMode,
                backlogMode = if (pr3) RvcBacklog.CAP_3 else RvcBacklog.CAP_1_5,
                adpfTight = pr3,
                npuGreyNeon = true,
                hubertNpu = (isMtk || isQcom) && strong,
                fusedNeon = spec.fp16 && strong,
                indexRate = 0.25f,
                protect = 0.33f,
                gateDb = LiveRvc.GATE_DB,
                phaseLock = false,
                useFcpeIfReady = false,
                preset = Preset.BALANCED,
            )
        }
    }

    /**
     * Gabungkan preset pilihan pengguna dengan inti yang sudah ditentukan benchmark PR #3.
     *
     * Inti benchmark (tier, vocoder, pin, utas, bit fused/HuBERT, dan bucket index on/off)
     * ikut [RvcCalSettings.of] sehingga mengubahnya akan membatalkan profil cache shell.
     * Saat benchmark menang dan memenuhi target, inti itu dipertahankan; preset hanya
     * mengubah parameter lanjutan di luar identitas cache (backlog, ADPF, gerbang,
     * protect, phaseLock, dan nilai index di dalam bucket yang sama).
     * [benchCore] null berarti tidak ada inti benchmark yang perlu dipertahankan.
     */
    fun mergeForPreset(benchCore: Recommendation?, presetRec: Recommendation): Recommendation {
        if (benchCore == null) return presetRec
        val sameIndexBucket = (presetRec.indexRate > 0.01f) == (benchCore.indexRate > 0.01f)
        return presetRec.copy(
            tier = benchCore.tier,
            vocoder = benchCore.vocoder,
            pinBigCores = benchCore.pinBigCores,
            featThreads = benchCore.featThreads,
            synThreads = benchCore.synThreads,
            hubertNpu = benchCore.hubertNpu,
            fusedNeon = benchCore.fusedNeon,
            indexRate = if (sameIndexBucket) presetRec.indexRate else benchCore.indexRate,
        )
    }

    fun formatSummary(spec: Spec): String {
        val name = listOf(spec.manufacturer, spec.model)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { "Android" }
        val socPart = spec.socModel.takeIf { it.isNotBlank() }?.let { soc ->
            val vLabel = when (spec.vendor) {
                Vendor.MEDIATEK -> "MediaTek"
                Vendor.QUALCOMM -> "Qualcomm"
                Vendor.OTHER -> null
            }
            if (vLabel != null && !soc.contains(vLabel, ignoreCase = true)) "$soc ($vLabel)" else soc
        }
        val corePart = if (spec.bigCores > 0) "${spec.cores}c (${spec.bigCores} big)" else "${spec.cores}c"
        val ramPart = if (spec.totalRamMb > 0L) {
            val gb = ((spec.totalRamMb + 512L) / 1024L).coerceAtLeast(1L)
            "${gb} GB RAM"
        } else null
        val androidPart = spec.androidRelease.takeIf { it.isNotBlank() }?.let { "Android $it" }
        return listOfNotNull(name, socPart, corePart, ramPart, androidPart).joinToString(" · ")
    }
}
