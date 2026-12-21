package com.taocrypt.micmask

import android.media.AudioAttributes
import android.media.MediaPlayer
import java.io.File

/**
 * Model-repository "voice preview" player: MediaPlayer at media volume (USAGE_MEDIA), sounds only on this device's speaker / headphones, never enters the voice-change chain or the mic.
 * Does not request audio focus (same as the sound-pack in-page preview SoundPreview), so it can play while voice changing is running without interrupting injection or a call.
 * Only one playback at a time: play stops first. Call on the main thread only.
 */
object VoicePreviewPlayer {
    private var mp: MediaPlayer? = null
    private var gen = 0

    /** Play [f]; [onEnd] on finish, [onError] on error (no callback when interrupted by stop / a new play) */
    fun play(f: File, onEnd: () -> Unit, onError: (String) -> Unit) {
        stop()
        val my = ++gen
        val p = MediaPlayer()
        try {
            p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            p.setDataSource(f.absolutePath)
            p.setOnCompletionListener { if (gen == my) { stop(); onEnd() } }
            p.setOnErrorListener { _, what, extra -> if (gen == my) { stop(); onError("MediaPlayer $what/$extra") }; true }
            p.prepare()
            mp = p
            p.start()
        } catch (t: Throwable) {
            runCatching { p.release() }
            if (mp === p) mp = null
            throw t
        }
    }

    /** Current position / total duration (ms); null when not playing */
    fun position(): Pair<Int, Int>? = mp?.let { p -> runCatching { p.currentPosition to p.duration }.getOrNull() }

    fun stop() {
        gen++
        mp?.let { p -> runCatching { p.stop() }; runCatching { p.release() } }
        mp = null
    }
}
