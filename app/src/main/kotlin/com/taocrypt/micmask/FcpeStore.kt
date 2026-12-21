package com.taocrypt.micmask

import android.content.Context
import java.io.File

/**
 * FCPE pitch model (used only when "pitch algorithm" is set to FCPE for realtime AI voice conversion; RMVPE remains the default).
 *
 *  - Model: fcpe_c_v001 bundled with torchfcpe 0.0.4 (MIT, (c) 2023 CN_ChiTu, https://github.com/CNChTu/FCPE),
 *    exported by MicMask to ONNX with INT8 (static QDQ) quantization: input mel [1,T,128] -> output salience [1,T,360].
 *    The mel frontend and decoding live in core/Fcpe.kt.
 *  - Like HuBERT / RMVPE, it is downloaded only from model repositories the user adds themselves
 *    (Settings -> Model repositories); no URL is hardcoded in the App:
 *    the "pitch" section of the models.json manifest (see ModelRepo); sha256 / size follow the manifest and are verified;
 *    with multiple repositories, repository order takes priority and entries with the same sha256 fall back in turn.
 *    It is not placed in the base section: old versions would treat base as base files required for every voice.
 *    The official repository's current file: 14,787,314 B, sha256 46c0e81a0d115e068f49df8d957fb29cc19d7e101b23013ce933e190de84f7e6.
 *  - Stored in ModelStore.internalDir under its original filename; if downloaded when realtime voice conversion
 *    starts, it is handed to the shell together with the others (ModelStore.liveNames), so switching the
 *    algorithm mid-conversion does not require re-uploading the model.
 */
object FcpeStore {
    const val FILE = ModelStore.FCPE

    /** FCPE unavailable from any repository: [noRepo] = no repository added / enabled; otherwise no enabled repository's manifest contains FCPE */
    class Missing(val noRepo: Boolean) : java.io.IOException(
        if (noRepo) tr("No model repository is enabled") else tr("None of the added model repositories has the FCPE model"))

    /** Downloaded via a .part rename; if the file exists it is complete (sha256 was verified against the manifest at download time) */
    fun file(ctx: Context): File? = ModelStore.locate(ctx, FILE)?.takeIf { it.length() > 0 }
    fun ready(ctx: Context) = file(ctx) != null

    /** Download from the repository manifest [man] and verify (size + sha256); [man] == null means no enabled repository. Throws [Missing] if unavailable, other failures throw exceptions with a user-facing message */
    fun download(ctx: Context, man: com.taocrypt.micmask.repo.ModelRepo.Manifest?, progress: (Float) -> Unit) {
        if (ready(ctx)) { progress(1f); return }
        if (man == null) throw Missing(true)
        if (!com.taocrypt.micmask.repo.ModelRepo.downloadPitch(man, FILE, File(ModelStore.internalDir(ctx), FILE), progress)) throw Missing(false)
    }

    fun delete(ctx: Context) { ModelStore.candidateDirs(ctx).forEach { File(it, FILE).delete() } }
}
