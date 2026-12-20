package com.danzfadlullah.npuprobe

import android.app.Activity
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
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.sin

/**
 * Aplikasi probe HuBERT NPU: uji operator mini, bisect tahap HuBERT, lalu graf penuh dengan
 * beberapa varian, semuanya dibandingkan CPU vs NPU. Hasil tampil di layar dan bisa dibagikan.
 */
class MainActivity : Activity() {
    private lateinit var status: TextView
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
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 3f))

        fun button(label: String, action: () -> Unit) {
            val b = Button(this).apply {
                text = label
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setOnClickListener { if (!busy) action() }
            }
            root.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        button("1. Info perangkat & LiteRT") { bg { info() } }
        button("2. Unduh model hubert (117 MB)") { bg { download() } }
        button("3. Pilih file hubert_dyn8.onnx") { pickModel() }
        button("4. Uji operator (CPU vs NPU)") { bg { opTests() } }
        button("5. Bisect tahap HuBERT") { bg { bisect() } }
        button("6. Graf penuh: exact") { bg { full(HubertGraph.Variant.EXACT) } }
        button("7. Graf penuh: exact + skalar rank-1") { bg { full(HubertGraph.Variant.EXACT_R1) } }
        button("8. Graf penuh: GELU tanh") { bg { full(HubertGraph.Variant.GELU_TANH) } }
        button("9. Graf penuh: LayerNorm RSQRT") { bg { full(HubertGraph.Variant.NORM_RSQRT) } }
        button("10. Bagikan log") { LogShare.share(this) }
        button("11. Bersihkan log") { ProbeLog.clear(); render(force = true) }

        setContentView(root)
        render(force = true)
    }

    override fun onDestroy() {
        exec.shutdownNow()
        super.onDestroy()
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
            try { block() } catch (t: Throwable) {
                log("GAGAL: ${t.javaClass.simpleName}: ${t.message}")
                t.stackTrace.take(4).forEach { log("    at $it") }
            } finally {
                busy = false
                render(force = true)
            }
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
        log("Model ${m.absolutePath} ada=${m.isFile} ukuran=${m.length()}")
        ModelSource.verify(m)?.let { log("Verifikasi: $it") } ?: log("Verifikasi: cocok dengan model resmi")
    }

    private fun download() {
        log("=== Unduh model ===")
        log("URL ${ModelSource.URL}")
        var lastPct = -1
        val f = ModelSource.download(this) { done, total ->
            val pct = if (total > 0) (done * 100 / total).toInt() else -1
            if (pct != lastPct && pct % 5 == 0) { lastPct = pct; ui.post { status.text = ProbeLog.text() + "\nMengunduh $done / $total" } }
        }
        log("Selesai: ${f.absolutePath} (${f.length()} byte), verifikasi OK")
    }

    private val REQ_PICK = 1001

    private fun pickModel() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(i, REQ_PICK)
    }

    @Deprecated("Activity result klasik, tanpa dependensi tambahan")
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

    private fun modelOrNull(): File? {
        val f = ModelSource.target(this)
        if (!f.isFile || f.length() < 1_000_000) {
            log("Model belum ada. Unduh dulu (tombol 2) atau pilih file (tombol 3).")
            return null
        }
        ModelSource.verify(f)?.let { log("Catatan: $it") }
        return f
    }

    private fun tmpTflite(name: String): File = File(cacheDir, "$name.tflite").also { it.parentFile?.mkdirs() }

    private fun opTests() {
        log("=== Uji operator (CPU vs NPU) ===")
        val cases = OpCases.all()
        log("${cases.size} kasus, libDir=${runner.libDir() ?: "?"}")
        for (c in cases) {
            val g = Tflite.G()
            val out = c.build(HubertGraph.B(g))
            val f = tmpTflite("op_${c.name}")
            Tflite.write(g, listOf(out), f, "op_${c.name}")
            val cpu = runner.run(f, c.inputs, npu = false, tag = c.name)
            if (!cpu.ok) { log("[${c.name}] CPU gagal: ${cpu.err}"); continue }
            val ref = c.ref(c.inputs)
            val expect = cpu.arrays.firstOrNull()
            log("[${c.name}] CPU vs referensi: ${ProbeMath.describe("cpu", expect, ref)} (${"%.0f".format(cpu.ms)}ms)")
            val npu = runner.run(f, c.inputs, npu = true, tag = c.name)
            if (!npu.ok) { log("[${c.name}] NPU gagal: ${npu.err}"); continue }
            log("[${c.name}] NPU vs CPU: ${ProbeMath.describe("npu", npu.arrays.firstOrNull(), expect)} (${"%.0f".format(npu.ms)}ms)")
            f.delete()
        }
        log("=== Uji operator selesai ===")
    }

    private fun bisect() {
        val model = modelOrNull() ?: return
        log("=== Bisect tahap HuBERT ===")
        val built = HubertGraph.build(model, HubertGraph.Variant.EXACT, stageOutputs = true)
        val f = tmpTflite("hubert_stages")
        log("Menulis graf tahap (${built.g.ops.size} operator)...")
        Tflite.write(built.g, built.outputs, f, "hubert_stages")
        log("Ukuran ${f.length() shr 20} MB; menjalankan CPU...")
        val input = FloatArray(HubertGraph.N_IN) { (sin(it * 0.01) * 0.1).toFloat() }
        val cpu = runner.run(f, listOf(input), npu = false, tag = "hubert_stages")
        if (!cpu.ok) { log("CPU gagal: ${cpu.err}"); return }
        log("CPU selesai ${"%.0f".format(cpu.ms)}ms, ${cpu.arrays.size} output")
        log("Menjalankan NPU (kompilasi bisa 30-60 detik)...")
        val npu = runner.run(f, listOf(input), npu = true, tag = "hubert_stages")
        if (!npu.ok) { log("NPU gagal: ${npu.err}"); return }
        log("NPU selesai ${"%.0f".format(npu.ms)}ms")
        var firstBad = ""
        for (i in built.labels.indices) {
            val a = npu.arrays.getOrNull(i); val b = cpu.arrays.getOrNull(i)
            val line = ProbeMath.describe(built.labels[i], a, b)
            log("  $line")
            if (firstBad.isEmpty() && a != null) {
                val nan = ProbeMath.nanCount(a) > 0 || ProbeMath.infCount(a) > 0
                val cos = if (b != null) ProbeMath.cosine(a, b) else Double.NaN
                if (nan || (!cos.isNaN() && cos < 0.9)) firstBad = built.labels[i]
            }
        }
        if (firstBad.isNotEmpty()) log("Tahap pertama yang menyimpang: $firstBad")
        else log("Semua tahap cocok (tidak mereproduksi NaN)")
    }

    private fun full(variant: HubertGraph.Variant) {
        val model = modelOrNull() ?: return
        log("=== Graf penuh, varian ${variant.label} ===")
        val built = HubertGraph.build(model, variant, stageOutputs = false)
        val f = tmpTflite("hubert_full_${variant.name}")
        log("Menulis graf (${built.g.ops.size} operator)...")
        Tflite.write(built.g, built.outputs, f, "hubert_full")
        log("Ukuran ${f.length() shr 20} MB; menjalankan CPU...")
        val input = FloatArray(HubertGraph.N_IN) { (sin(it * 0.01) * 0.1).toFloat() }
        val cpu = runner.run(f, listOf(input), npu = false, tag = "full_${variant.name}")
        if (!cpu.ok) { log("CPU gagal: ${cpu.err}"); return }
        log("CPU selesai ${"%.0f".format(cpu.ms)}ms")
        log("Menjalankan NPU (kompilasi bisa 30-60 detik)...")
        val npu = runner.run(f, listOf(input), npu = true, tag = "full_${variant.name}")
        if (!npu.ok) { log("NPU gagal: ${npu.err}"); return }
        log("NPU selesai ${"%.0f".format(npu.ms)}ms")
        log(ProbeMath.describe("NPU vs CPU", npu.arrays.firstOrNull(), cpu.arrays.firstOrNull()))
        f.delete()
    }
}