// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.service

import android.content.Context
import android.util.Log
import com.couchsubs.mobile.core.DubbingVoice
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import java.io.File

/** Uygulamayla gelen Supertonic 3 sesleri (cihazda çalışır): 5 kadın (sid 0-4), 5 erkek (sid 5-9). */
class NaturalVoice(private val context: Context) {
    val available = runCatching { context.assets.list("supertonic").orEmpty().contains("voice.bin") }.getOrDefault(false)
    private var failed = false

    private val engine: OfflineTts? by lazy {
        fun file(name: String) = "supertonic/$name"
        try {
            OfflineTts(context.assets, OfflineTtsConfig(model = OfflineTtsModelConfig(
                supertonic = OfflineTtsSupertonicModelConfig(
                    durationPredictor = file("duration_predictor.int8.onnx"),
                    textEncoder = file("text_encoder.int8.onnx"),
                    vectorEstimator = file("vector_estimator.int8.onnx"),
                    vocoder = file("vocoder.int8.onnx"),
                    ttsJson = file("tts.json"),
                    unicodeIndexer = file("unicode_indexer.bin"),
                    voiceStyle = file("voice.bin"),
                ),
                numThreads = 4,
            )))
        } catch (error: Throwable) {
            Log.w(TAG, "model", error)
            null
        }
    }

    /** Cümleyi [target] dosyasına WAV olarak yazar; olmazsa false (telefonun sesine düşülür). Yalnız tek iş parçacığından. */
    fun synthesize(text: String, voice: DubbingVoice, target: File): Boolean {
        if (!available || failed) return false
        return try {
            val number = voice.id.substringAfter('_').toInt() - 1
            val sid = if (voice.female) number else 5 + number
            val audio = engine?.generateWithConfig(text, GenerationConfig(sid = sid, speed = 1.05f, extra = mapOf("lang" to "tr")))
            audio != null && audio.samples.isNotEmpty() && audio.save(target.absolutePath)
        } catch (error: Throwable) {
            Log.w(TAG, "speech", error)
            failed = true
            false
        }
    }

    private companion object { const val TAG = "CouchSubsVoice" }
}
