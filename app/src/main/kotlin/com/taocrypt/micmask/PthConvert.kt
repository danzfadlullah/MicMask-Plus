package com.taocrypt.micmask

import ai.onnxruntime.OrtEnvironment
import android.content.Context
import android.net.Uri
import micmask.core.PthImport
import java.io.File
import java.util.zip.ZipInputStream

/**
 * On-device conversion of RVC .pth to MicMask streaming models (standard tier 0.35 s + power-saving tier 0.55 s).
 * Template package assets/pthkit.zip: <v1|v2>_<32|40|48>k_L<35|55>_{f32,qdq}.onnx + .plan, cal.bin holds 8 calibration-feature segments.
 * Only v1/v2 inference models with pitch (f0=1) are supported; no index retrieval included.
 */
object PthConvert {

    /** @return voice/timbre id (generates standard-tier + power-saving-tier files) */
    fun run(ctx: Context, uri: Uri, displayName: String, progress: (String) -> Unit): String =
        PthInstall.convertOnce(uri.toString(), displayName) { convert(ctx, uri, displayName, progress) }

    private fun convert(ctx: Context, uri: Uri, displayName: String, progress: (String) -> Unit): String {
        val work = java.nio.file.Files.createTempDirectory(ctx.cacheDir.toPath(), "pthimport-").toFile()
        try {
            progress(tr("Reading .pth"))
            val pthFile = File(work, "in.pth")
            ctx.contentResolver.openInputStream(uri)!!.use { i -> pthFile.outputStream().use { i.copyTo(it, 1 shl 20) } }
            PthImport.openPth(pthFile).use { p ->
                val inf = PthImport.info(p)
                L.i("pth import $displayName: version=${inf.version} sr=${inf.sr} f0=${inf.f0} ups=${inf.upsample}")
                if (inf.f0 != 1) throw IllegalArgumentException(tr("Models without pitch (f0=0) are not supported"))
                if (inf.version != "v1" && inf.version != "v2") throw IllegalArgumentException(tr("Unsupported version {0}", inf.version))
                if (inf.sr !in listOf(32000, 40000, 48000)) throw IllegalArgumentException(tr("Unsupported sample rate {0}", inf.sr))
                val base = "${inf.version}_${inf.sr / 1000}k"
                val need = setOf("cal.bin") + listOf("L35", "L55").flatMap { l -> listOf("${base}_$l.plan", "${base}_${l}_f32.onnx", "${base}_${l}_qdq.onnx") }
                ctx.assets.open("pthkit.zip").use { a -> ZipInputStream(a.buffered()).use { z ->
                    while (true) { val e = z.nextEntry ?: break
                        if (e.name in need) File(work, e.name).outputStream().use { z.copyTo(it) } } } }
                val miss = need.filter { !File(work, it).exists() }
                if (miss.isNotEmpty()) throw IllegalStateException(tr("Template missing: {0}", miss.joinToString()))
                val emb = if (inf.version == "v2") 768 else 256
                val cal = PthImport.readCal(File(work, "cal.bin"), emb)
                val vid = displayName.substringBeforeLast('.').replace(Regex("[^\\p{L}\\p{N}-]+"), "_").trim('_').ifEmpty { "pth" }
                val dir = ModelStore.internalDir(ctx).also { it.mkdirs() }
                val env = OrtEnvironment.getEnvironment()
                val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
                val staged = java.nio.file.Files.createTempDirectory(dir.toPath(), ".pth-stage-").toFile()
                try {
                    for ((l, suffix) in listOf("L35", "L55").zip(PthInstall.suffixes)) {
                        val tier = if (l == "L35") tr("Standard") else tr("Battery saver")
                        val plan = PthImport.parsePlan(File(work, "${base}_$l.plan").readText())
                        val w = PthImport.weights(p, plan)
                        val dst = File(staged, vid + suffix)
                        val t0 = System.currentTimeMillis()
                        PthImport.build(env, plan, w, File(work, "${base}_${l}_f32.onnx"), File(work, "${base}_${l}_qdq.onnx"), cal, emb,
                            File(work, "tmp_f32.onnx"), dst, threads) { s, _ -> progress("$tier · ${trStep(s)}") }
                        L.i("pth import → ${dst.name} ${dst.length() shr 20}MB, took ${System.currentTimeMillis() - t0}ms")
                    }
                    PthInstall.publish(dir, ModelStore.externalDir(ctx), staged, vid)
                    return vid
                } finally { staged.deleteRecursively() }
            }
        } finally { work.deleteRecursively() }
    }

    private fun trStep(s: String): String = when {
        s.startsWith("Calibrating ") -> tr("Calibrating {0}", s.removePrefix("Calibrating "))
        s.startsWith("Assembling") -> tr("Assembling model")
        s == "Quantizing" -> tr("Quantizing")
        else -> tr("Done")
    }
}

/** RVC .index -> <voice>_stream_index.bin */
object IndexConvert {
    /** Values for the AI-page "advanced" retrieval-count cap: 10k (default, same as old versions) / 30k / all */
    const val CAP_KEY = "ai_index_cap"
    const val CAP_DEFAULT = 10000
    val CAPS = intArrayOf(10000, 30000, Int.MAX_VALUE)
    fun cap(ctx: Context): Int = Prefs.main(ctx).getInt(CAP_KEY, CAP_DEFAULT).let { if (it in CAPS) it else CAP_DEFAULT }

    /** Retained vectors kept x d x 4 occupy at most 40% of this process's Java heap cap; never below 10k (the old-version default, which ran fine) */
    fun memBudget(): Long = (Runtime.getRuntime().maxMemory() * 0.4).toLong().coerceAtLeast(CAP_DEFAULT * 768L * 4)
    /** Estimate by memory how many v2 (768-dim) entries can be kept at most, for UI hints */
    fun maxKeepV2(): Int = micmask.core.FaissImport.maxKeep(768, memBudget())

    fun run(ctx: Context, uri: Uri, vid: String): micmask.core.FaissImport.Info {
        val dir = ModelStore.internalDir(ctx).also { it.mkdirs() }
        val dst = File(dir, ModelStore.voiceFile(vid, ModelStore.LIVE_INDEX))
        val cap = cap(ctx); val budget = memBudget()
        lateinit var inf: micmask.core.FaissImport.Info
        writeAtomic(dst) { tmp ->
            inf = ctx.contentResolver.openInputStream(uri)!!.use { micmask.core.FaissImport.convert(it, tmp, cap = cap, maxBytes = budget) }
        }
        L.i("index import → ${dst.name}: originally ${inf.ntotal} entries, cap ${if (cap == Int.MAX_VALUE) "all" else cap}, kept ${inf.kept} entries × ${inf.d} dims, " +
            "${inf.nlist} clusters → ${inf.lists} groups, ${dst.length() shr 20}MB; heap cap ${Runtime.getRuntime().maxMemory() shr 20}MB, budget ${budget shr 20}MB" +
            if (inf.memCapped) " (reduced to ${inf.limit} entries due to memory)" else "")
        return inf
    }

    /** Find a voice/timbre for a .index: if exactly one .pth was imported in the same batch use it; otherwise find the voice/timbre name contained in the file name (longest match) */
    fun pickVoice(ctx: Context, fileName: String, batch: List<String>): String? {
        if (batch.size == 1) return batch[0]
        val n = fileName.lowercase()
        return (batch + ModelStore.voices(ctx)).distinct().filter { it.length >= 2 && n.contains(it.lowercase()) }.maxByOrNull { it.length }
    }
}
