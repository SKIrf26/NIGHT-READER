package app.nightowl.core.playback

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

data class VoiceInfo(
    val engine: String,
    val engineLabel: String,
    val name: String,
    val locale: Locale,
    val quality: Int,
    val network: Boolean,
    val installed: Boolean,
) {
    val key: String get() = "$engine|$name"
    /** High / very-high quality voices are the neural "natural" ones on most engines. */
    val natural: Boolean get() = quality >= Voice.QUALITY_HIGH || engine !in basicEngines
    val label: String get() {
        val variant = name.removePrefix(locale.toLanguageTag().lowercase()).trim('-', '_', ' ')
            .replace("-x-", " ").replace("x-", "").replace('-', ' ').replace('_', ' ')
            .ifBlank { name }
        return "${locale.displayName} · $variant"
    }
}

private val basicEngines = setOf("com.google.android.tts", "com.samsung.SMT", "com.svox.pico", "com.android.tts", "com.svox.classic")

/** Finds every voice of every installed text-to-speech engine. */
object VoiceCatalog {

    suspend fun engines(context: Context): List<TextToSpeech.EngineInfo> {
        val t = open(context, null) ?: return emptyList()
        return try { t.engines } finally { t.shutdown() }
    }

    suspend fun load(context: Context): List<VoiceInfo> {
        val out = ArrayList<VoiceInfo>()
        for (e in engines(context)) {
            val t = open(context, e.name) ?: continue
            try {
                val voices = runCatching { t.voices }.getOrNull() ?: emptySet()
                for (v in voices) {
                    val feats = v.features ?: emptySet()
                    out.add(
                        VoiceInfo(
                            engine = e.name, engineLabel = e.label, name = v.name, locale = v.locale,
                            quality = v.quality, network = v.isNetworkConnectionRequired,
                            installed = !feats.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED),
                        )
                    )
                }
            } finally { t.shutdown() }
        }
        return out.sortedWith(compareByDescending<VoiceInfo> { it.quality }.thenBy { it.locale.displayName }.thenBy { it.name })
    }

    private suspend fun open(context: Context, engine: String?): TextToSpeech? {
        val ready = CompletableDeferred<Boolean>()
        val listener = TextToSpeech.OnInitListener { ready.complete(it == TextToSpeech.SUCCESS) }
        val t = if (engine == null) TextToSpeech(context.applicationContext, listener)
                else TextToSpeech(context.applicationContext, listener, engine)
        val ok = withTimeoutOrNull(8000) { ready.await() } ?: false
        if (!ok) { t.shutdown(); return null }
        return t
    }

    // ---- previews ---------------------------------------------------------
    private var preview: TextToSpeech? = null
    private var previewEngine: String? = null

    suspend fun preview(context: Context, v: VoiceInfo, text: String, speed: Float = 1f, pitch: Float = 1f) {
        if (preview == null || previewEngine != v.engine) {
            preview?.shutdown()
            preview = open(context, v.engine)
            previewEngine = v.engine
        }
        val t = preview ?: return
        runCatching { t.voices?.firstOrNull { it.name == v.name }?.let { t.setVoice(it) } }
        t.setSpeechRate(speed)
        t.setPitch(pitch)
        t.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "preview")
    }

    fun stopPreview() { preview?.stop() }
}
