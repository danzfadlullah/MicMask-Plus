package com.danzfadlullah.npuprobe

import android.content.ContextWrapper
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.NpuCompatibilityChecker
import java.io.File

/**
 * Menjalankan satu file .tflite di CPU lalu NPU lewat LiteRT CompiledModel, memakai
 * pengaturan yang sama dengan aplikasi utama (cache kompilasi di cacheDir per graf).
 */
class LiteRtRunner(private val cacheRoot: File) {

    data class Out(val ok: Boolean, val arrays: List<FloatArray>, val ms: Double, val err: String?)

    private class CacheCtx(private val dir: File) : ContextWrapper(null) {
        override fun getCacheDir(): File = dir
    }

    fun libDir(): String? = runCatching {
        (LiteRtRunner::class.java.classLoader as? dalvik.system.BaseDexClassLoader)
            ?.findLibrary("LiteRtDispatch_MediaTek")?.let { File(it).parent }
    }.getOrNull()

    fun npuChecker(): String = runCatching {
        NpuCompatibilityChecker.Mediatek.isDeviceSupported().toString()
    }.getOrElse { "error ${it.javaClass.simpleName}: ${it.message}" }

    fun accelerators(): String = runCatching {
        Environment.create(envOptions()).use { it.getAvailableAccelerators().toString() }
    }.getOrElse { "error ${it.javaClass.simpleName}: ${it.message}" }

    private fun envOptions(): Map<Environment.Option, String> {
        val lib = libDir() ?: return emptyMap()
        return mapOf(Environment.Option.DispatchLibraryDir to lib, Environment.Option.CompilerPluginLibraryDir to lib)
    }

    /** [npu] true = Accelerator.NPU, false = Accelerator.CPU. Cache kompilasi terpisah per tag. */
    fun run(tflite: File, inputs: List<FloatArray>, npu: Boolean, tag: String): Out {
        val accel = if (npu) Accelerator.NPU else Accelerator.CPU
        val cache = File(cacheRoot, (if (npu) "npu_" else "cpu_") + tag)
        cache.mkdirs()
        runCatching { android.system.Os.setenv("TMPDIR", cache.absolutePath, true) }
        val opts = if (npu) envOptions() else emptyMap()
        var env: Environment? = null
        var model: CompiledModel? = null
        var ins: List<*>? = null
        var outs: List<*>? = null
        val t0 = System.nanoTime()
        return try {
            env = Environment.create(CacheCtx(cache), opts, true)
            model = CompiledModel.create(tflite.path, CompiledModel.Options(accel), env)
            val inBufs = model.createInputBuffers()
            val outBufs = model.createOutputBuffers()
            ins = inBufs; outs = outBufs
            if (inBufs.size != inputs.size) {
                return Out(false, emptyList(), 0.0, "jumlah input ${inBufs.size} != ${inputs.size}")
            }
            inBufs.forEachIndexed { i, b -> b.writeFloat(inputs[i]) }
            model.run(inBufs, outBufs)
            val arrays = outBufs.map { it.readFloat() }
            Out(true, arrays, (System.nanoTime() - t0) / 1e6, null)
        } catch (t: Throwable) {
            Out(false, emptyList(), (System.nanoTime() - t0) / 1e6, "${t.javaClass.simpleName}: ${t.message?.lineSequence()?.take(3)?.joinToString(" | ")}")
        } finally {
            @Suppress("UNCHECKED_CAST")
            runCatching { (ins as? List<AutoCloseable>)?.forEach { it.close() } }
            @Suppress("UNCHECKED_CAST")
            runCatching { (outs as? List<AutoCloseable>)?.forEach { it.close() } }
            runCatching { model?.close() }
            runCatching { env?.close() }
        }
    }
}