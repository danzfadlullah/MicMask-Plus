package com.danzfadlullah.npuprobe

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.sin

/**
 * Probe HuBERT NPU versi sederhana: satu tombol.
 *
 * - Model wajib ada dulu (unduh otomatis dari backup models-v1 atau impor file sendiri),
 *   sama seperti MicMask yang minta model esensial sebelum bisa dipakai.
 * - Satu tombol "Mulai uji" menjalankan semua uji berurutan: operator mini, bisect tahap,
 *   lalu graf penuh dengan beberapa varian perbaikan.
 * - Log otomatis disimpan ke folder Download setiap uji selesai, tanpa tombol tambahan.
 */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var runBtn: Button
    private lateinit var runner: LiteRtRunner
    private val exec = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private var lastRender = 0L
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runner = LiteRtRunner(cacheDir)
        ProbeLog.clear()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
        }
        val scroll = ScrollView(this)
        status = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(Color.parseColor("#DDDDDD"))
            setBackgroundColor(Color.parseColor("#101014"))
            setPadding(16, 16, 16, 16)
            movementMethod = ScrollingMovementMethod()
        }
        scroll.addView(status, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        runBtn = Button(this).apply {
            gravity = Gravity.CENTER
            setOnClickListener { if (!busy) onPrimary() }
        }
        root.addView(runBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)
        refreshButton()
        render(force = true)
    }

    override fun onDestroy() {
        exec.shutdownNow()
        super.onDestroy()
    }

    private fun modelReady(): Boolean = ModelSource.target(this).let { it.isFile && it.length() > 1_000_000 }

    private fun refreshButton() {
        ui.post {
            runBtn.text = if (modelReady()) "Mulai uji" else "Model belum ada, unduh atau impor dulu"
        }
    }

    private fun onPrimary() {
        if (modelReady()) runAll() else askModel()
    }

    private fun askModel() {
        AlertDialog.Builder(this)
            .setTitle("Model HuBERT belum ada")
            .setMessage("Uji NPU butuh hubert_dyn8.onnx (117 MB). Unduh dari backup resmi atau impor file yang sudah kamu punya.")
            .setPositiveButton("Unduh") { _, _ -> bg { download() } }
            .setNegativeButton("Impor file") { _, _ -> pickModel() }
            .show()
    }

    private fun render(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastRender < 120) return
        lastRender = now
        ui.post { status.text = ProbeLog.text() }
    }

    private fun log(s: String) {
        ProbeLog.add(s)
        render()
    }

    private fun bg(block: () -> Unit) {
        busy = true
        exec.execute {
            try {
                block()
            } catch (t: Throwable) {
                log("GAGAL: ${t.javaClass.simpleName}: ${t.message}")
                t.stackTrace.take(4).forEach { log("    at $it") }
            } finally {
                busy = false
                saveLogQuietly()
                refreshButton()
                render(force = true)
            }
        }
    }

    /**
     * Paketkan seluruh hasil uji jadi satu ZIP di folder Download.
     * [announce] false dipakai di tengah run agar berkas lama tidak menumpuk;
     * true dipakai sekali di akhir (path + Toast), isi ZIP saat itu sudah lengkap.
     */
    private fun saveLogQuietly(announce: Boolean = true) {
        if (!announce) return
        val path = runCatching { LogShare.saveZip(this) }.getOrNull() ?: return
        ProbeLog.add("ZIP tersimpan: $path")
        ui.post { Toast.makeText(this, "Hasil tersimpan di $path", Toast.LENGTH_LONG).show() }
    }

    private fun download() {
        log("=== Unduh model ===")
        log("URL ${ModelSource.URL}")
        val f = ModelSource.download(this) { done, total ->
            if (total > 0) ui.post { status.text = ProbeLog.text() + "\nMengunduh ${done * 100 / total}% ($done / $total byte)" }
        }
        log("Selesai: ${f.absolutePath} (${f.length()} byte), verifikasi SHA-256 OK")
    }

    private val REQ_PICK = 1001

    private fun pickModel() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(i, REQ_PICK)
    }

    @Deprecated("Hasil aktivitas klasik, tanpa dependensi tambahan")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != Activity.RESULT_OK) return
        val uri: Uri = data?.data ?: return
        bg {
            log("=== Impor model pilihan ===")
            val dst = ModelSource.target(this)
            contentResolver.openInputStream(uri)?.use { ins -> dst.outputStream().use { ins.copyTo(it) } }
                ?: error("tidak bisa membaca file")
            val why = ModelSource.verify(dst)
            if (why == null) log("Model cocok dengan resmi: ${dst.absolutePath}")
            else log("PERINGATAN: $why (tetap dipakai untuk uji)")
        }
    }

    // ---------------------------------------------------------------- satu tombol: semua uji

    private fun runAll() {
        bg {
            info()
            bisect()
            opTests()
            full(HubertGraph.Variant.EXACT)
            full(HubertGraph.Variant.EXACT_R1)
            full(HubertGraph.Variant.GELU_TANH)
            full(HubertGraph.Variant.NORM_RSQRT)
            clearAllCaches()
            log("=== Semua uji selesai ===")
        }
    }

    private fun info() {
        log("=== Info perangkat ===")
        log("Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})")
        log("Perangkat ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        log("SoC ${android.os.Build.SOC_MANUFACTURER} ${android.os.Build.SOC_MODEL} (hw ${android.os.Build.HARDWARE})")
        log("NpuCompatibilityChecker.Mediatek = ${runner.npuChecker()}")
        log("Akselerator LiteRT = ${runner.accelerators()}")
        log("libDir = ${runner.libDir() ?: "tidak ditemukan"}")
        val m = ModelSource.target(this)
        log("Model ${m.absolutePath} ukuran=${m.length()}")
        ModelSource.verify(m)?.let { log("Verifikasi: $it") } ?: log("Verifikasi: cocok dengan model resmi")
    }

    private fun tmpTflite(name: String): File = File(cacheDir, "$name.tflite").also { it.parentFile?.mkdirs() }

    private fun opTests() {
        log("=== Uji operator (CPU vs NPU) ===")
        val cases = OpCases.all()
        log("${cases.size} kasus")
        for (c in cases) {
            val g = Tflite.G()
            val out = c.build(HubertGraph.B(g))
            val f = tmpTflite("op_${c.name}")
            Tflite.write(g, listOf(out), f, "op_${c.name}")
            val cpu = runner.run(f, c.inputs, npu = false, tag = c.name)
            if (!cpu.ok) { log("[${c.name}] CPU gagal: ${cpu.err}"); continue }
            val expect = cpu.arrays.firstOrNull()
            log("[${c.name}] CPU vs referensi: ${ProbeMath.describe("cpu", expect, c.ref(c.inputs))} (${"%.0f".format(cpu.ms)}ms)")
            val npu = runner.run(f, c.inputs, npu = true, tag = c.name)
            if (!npu.ok) { log("[${c.name}] NPU gagal: ${npu.err}"); continue }
            log("[${c.name}] NPU vs CPU: ${ProbeMath.describe("npu", npu.arrays.firstOrNull(), expect)} (${"%.0f".format(npu.ms)}ms)")
            f.delete()
        }
    }

    private var firstBadStage = ""

    private fun bisect() {
        log("=== Bisect feature extractor (conv / GroupNorm / GELU) ===")
        val input = FloatArray(HubertGraph.N_IN) { (sin(it * 0.01) * 0.1).toFloat() }
        val src = ModelSource.target(this)
        fun feat(tag: String, layers: Int = 1, parts: Int = 3, variant: HubertGraph.Variant = HubertGraph.Variant.EXACT,
                 norm: HubertGraph.NormMode = HubertGraph.NormMode.AXIS2, proj: Boolean = false, pos: Boolean = false,
                 eps: Float = 1e-5f) = runTahap(
            tag,
            HubertGraph.build(src, variant, stageOutputs = false, featLayers = layers, featParts = parts, normMode = norm, includeProj = proj, includePos = pos, eps = eps),
            input,
        )
        // lapisan pertama, dipecah
        feat("feat1_conv", parts = 1)
        feat("feat1_conv_gn", parts = 2)
        feat("feat1_conv_gn_gelu", parts = 3)
        // varian untuk menghindari skalar rank-0 / bentuk norm 4D
        feat("feat1_r1", parts = 3, variant = HubertGraph.Variant.EXACT_R1)
        feat("feat1_rsqrt", parts = 3, variant = HubertGraph.Variant.NORM_RSQRT)
        feat("feat1_transpose", parts = 3, norm = HubertGraph.NormMode.TRANSPOSE)
        feat("feat1_depthwise", parts = 3, norm = HubertGraph.NormMode.DEPTHWISE)
        feat("feat1_gn_only_depthwise", parts = 2, norm = HubertGraph.NormMode.DEPTHWISE)
        feat("feat1_bmm", parts = 3, norm = HubertGraph.NormMode.BMM)
        feat("feat1_gn_only_bmm", parts = 2, norm = HubertGraph.NormMode.BMM)
        feat("feat4_bmm", layers = 4, norm = HubertGraph.NormMode.BMM)
        feat("feat7_bmm", layers = 7, norm = HubertGraph.NormMode.BMM)
        // feature extractor utuh (tanpa proj/pos)
        feat("feat4_only", layers = 4)
        feat("feat7_only", layers = 7)
        // duga: varians sangat kecil + eps 1e-5 (subnormal fp16) di-flush ke 0 -> bagi nol
        feat("feat1_eps1e3", parts = 3, eps = 1e-3f)
        feat("feat1_eps1e2", parts = 3, eps = 1e-2f)
        log("=== Tahap lanjutan ===")
        feat("proj", layers = 7, proj = true)
        feat("pos", layers = 7, proj = true, pos = true)
        log(if (firstBadStage.isNotEmpty()) "Tahap pertama yang menyimpang: $firstBadStage" else "Semua tahap lolos (NaN tidak tereproduksi)")
    }

    /** Untuk keluaran 4D [1,1,T,C]: hitung jumlah kanal dengan varians ~0 (calon penyebab bagi nol). */
    private fun channelVarStats(label: String, a: FloatArray): String? {
        // bentuk T x C dideteksi dari panjang total; C = 512 atau 768 pada graf HuBERT
        val c = when {
            a.size % 512 == 0 -> 512
            a.size % 768 == 0 -> 768
            else -> return null
        }
        val t = a.size / c
        if (t < 2) return null
        var zero = 0; var tiny = 0
        var minV = Double.MAX_VALUE; var maxV = 0.0
        for (ch in 0 until c) {
            var m = 0.0
            for (i in 0 until t) m += a[i * c + ch].toDouble().takeIf { it.isFinite() } ?: 0.0
            m /= t
            var v = 0.0
            for (i in 0 until t) { val d = (a[i * c + ch].takeIf { it.isFinite() }?.toDouble() ?: 0.0) - m; v += d * d }
            v /= t
            if (v == 0.0) zero++ else if (v < 1e-6) tiny++
            if (v < minV) minV = v
            if (v > maxV) maxV = v
        }
        return "kanal T=$t C=$c: varians==0 -> $zero, <1e-6 -> $tiny, min=${"%.3e".format(minV)}, max=${"%.3g".format(maxV)}"
    }

    /** Jalankan satu graf tahap: NPU dulu, lalu CPU (bila bisa) sebagai pembanding. */
    private fun runTahap(label: String, built: HubertGraph.Built, input: FloatArray) {
        val f = tmpTflite("stage_$label")
        log("--- $label: ${built.g.ops.size} operator (${built.g.ts.size} tensor)")
        Tflite.write(built.g, built.outputs, f, "stage")
        val npu = runner.run(f, listOf(input), npu = true, tag = "stage_$label")
        val a = npu.arrays.firstOrNull()
        if (!npu.ok) log("  NPU gagal: ${npu.err?.take(140)}")
        if (a != null) log("  NPU: n=${a.size} NaN=${ProbeMath.nanCount(a)} inf=${ProbeMath.infCount(a)} " +
            "maxAbs=${"%.1f".format(ProbeMath.finiteMaxAbs(a))} >60000=${ProbeMath.nearFp16Limit(a)} (${"%.0f".format(npu.ms)}ms)")
        if (a != null) channelVarStats(label, a)?.let { log("  $it") }
        val cpu = runner.run(f, listOf(input), npu = false, tag = "stage_$label")
        val c = if (cpu.ok) cpu.arrays.firstOrNull() else null
        if (c != null) log("  CPU: NaN=${ProbeMath.nanCount(c)} inf=${ProbeMath.infCount(c)} " +
            "maxAbs=${"%.1f".format(ProbeMath.finiteMaxAbs(c))} · cos(NPU,CPU)=${"%.4f".format(ProbeMath.cosine(a ?: FloatArray(0), c))}")
        else log("  CPU gagal (${cpu.err?.take(90) ?: "?"})")
        if (firstBadStage.isEmpty() && a != null) {
            val bad = ProbeMath.nanCount(a) > 0 || ProbeMath.infCount(a) > 0 ||
                (c != null && ProbeMath.cosine(a, c) < 0.9)
            if (bad) firstBadStage = label
        }
        f.delete()
    }

    private fun full(variant: HubertGraph.Variant) {
        log("=== Graf penuh, varian ${variant.label} ===")
        val built = HubertGraph.build(ModelSource.target(this), variant, stageOutputs = false)
        val f = tmpTflite("hubert_full_${variant.name}")
        log("Menulis graf (${built.g.ops.size} operator)...")
        Tflite.write(built.g, built.outputs, f, "hubert_full")
        log("Ukuran ${f.length() shr 20} MB")
        val input = FloatArray(HubertGraph.N_IN) { (sin(it * 0.01) * 0.1).toFloat() }
        val cpu = runner.run(f, listOf(input), npu = false, tag = "full_${variant.name}")
        val c = if (cpu.ok) cpu.arrays.firstOrNull() else null
        if (c == null) log("CPU gagal (${cpu.err?.take(120) ?: "?"}), lanjut NPU saja")
        else log("CPU selesai ${"%.0f".format(cpu.ms)}ms, maxAbs=${"%.1f".format(ProbeMath.finiteMaxAbs(c))}")
        val npu = runner.run(f, listOf(input), npu = true, tag = "full_${variant.name}")
        if (!npu.ok) { log("NPU gagal: ${npu.err}"); f.delete(); return }
        val a = npu.arrays.firstOrNull()
        log("NPU selesai ${"%.0f".format(npu.ms)}ms")
        if (a != null) {
            log("NPU: n=${a.size} NaN=${ProbeMath.nanCount(a)} inf=${ProbeMath.infCount(a)} " +
                "maxAbs=${"%.1f".format(ProbeMath.finiteMaxAbs(a))} >60000=${ProbeMath.nearFp16Limit(a)}")
            if (c != null) log(ProbeMath.describe("NPU vs CPU", a, c))
        }
        f.delete()
    }

    /** Bersihkan semua cache kompilasi LiteRT setelah satu sesi uji (bisa ratusan MB per graf). */
    private fun clearAllCaches() {
        runCatching {
            cacheDir.listFiles()?.filter { it.isDirectory && (it.name.startsWith("npu_") || it.name.startsWith("cpu_")) }
                ?.forEach { it.deleteRecursively() }
        }
    }
}
