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

    data class Recommendation(
        /** 0 = otomatis, 1 = standar 0.3s, 2 = hemat daya 0.5s, 3 = pro 0.25s */
        val tier: Int,
        /** "auto" / "ort" / "neon16" / "npu" */
        val vocoder: String,
        val pinBigCores: Boolean,
        val featThreads: Int,
        val synThreads: Int,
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

    /** Rekomendasi aman berbasis kelas perangkat saat tidak ada pemenang benchmark atau user melewati benchmark. */
    fun recommend(spec: Spec): Recommendation {
        val ramGb = spec.totalRamMb / 1024L
        val strong = spec.cores >= 8 && (spec.totalRamMb == 0L || ramGb >= 6L)
        val weak = spec.cores <= 4 || (spec.totalRamMb in 1L..3583L)
        val tier = when {
            weak -> 2 // hemat daya 0.5s
            else -> 0 // otomatis (aman untuk mid-range hingga flagship)
        }
        val vocoder = when {
            strong && spec.vendor == Vendor.MEDIATEK -> "auto"
            spec.fp16 -> "neon16"
            else -> "auto"
        }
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
        return Recommendation(
            tier = tier,
            vocoder = vocoder,
            pinBigCores = pin,
            featThreads = feat,
            synThreads = syn,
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
