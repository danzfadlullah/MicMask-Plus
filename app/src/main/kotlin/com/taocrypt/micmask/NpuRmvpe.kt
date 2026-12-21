package com.taocrypt.micmask

/** NPU RMVPE (MediaTek [MtkRmvpe] / Snapdragon [QnnRmvpe]): flat = Rmvpe.padMel's [mel][frame] flattening (t frames) -> salience [t*360] */
interface NpuRmvpe : java.io.Closeable {
    val t: Int
    var desc: String
    fun run(flat: FloatArray): FloatArray
}
