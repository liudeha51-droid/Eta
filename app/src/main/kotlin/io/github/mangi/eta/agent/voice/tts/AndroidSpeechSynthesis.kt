package io.github.mangi.eta.agent.voice.tts

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.voice.audio.SpeechErrorCode
import io.github.mangi.eta.agent.voice.audio.SpeechFailure
import io.github.mangi.eta.core.AppStrings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal suspend fun speakWithAndroid(
    context: Context,
    chunks: List<String>,
    onFirstAudio: () -> Unit,
) {
    val allMatched = chunks.mapNotNull { chunk ->
        DaFeiYuOfflinePack.findExactOrClose(context, chunk)?.let { chunk to it }
    }
    if (allMatched.size == chunks.size && allMatched.isNotEmpty()) {
        withContext(Dispatchers.IO) {
            for ((index, pair) in allMatched.withIndex()) {
                currentCoroutineContext().ensureActive()
                val played = DaFeiYuOfflinePack.playDirect(
                    context = context,
                    entry = pair.second,
                    stopRequested = { false },
                    onFirstAudio = { if (index == 0) onFirstAudio() },
                )
                if (!played) break
            }
        }
        return
    }

    val initialized = CompletableDeferred<Int>()
    val engine = TextToSpeech(context.applicationContext) { initialized.complete(it) }
    try {
        val status = withTimeout(10_000) { initialized.await() }
        if (status != TextToSpeech.SUCCESS) throw androidSpeechFailure()
        engine.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build())
        withTimeout(180_000) {
            for ((index, text) in chunks.withIndex()) {
                currentCoroutineContext().ensureActive()
                val packHit = DaFeiYuOfflinePack.findExactOrClose(context, text)
                if (packHit != null) {
                    val ok = withContext(Dispatchers.IO) {
                        DaFeiYuOfflinePack.playDirect(
                            context = context,
                            entry = packHit,
                            stopRequested = { false },
                            onFirstAudio = { if (index == 0) onFirstAudio() },
                        )
                    }
                    if (ok) continue
                }
                val id = "eta-${index}"
                val completed = CompletableDeferred<Boolean>()
                val listener = object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String) {
                        if (utteranceId == id && index == 0) onFirstAudio()
                    }

                    override fun onDone(utteranceId: String) {
                        if (utteranceId == id) completed.complete(true)
                    }

                    @Deprecated("Required by Android's utterance listener")
                    override fun onError(utteranceId: String) {
                        if (utteranceId == id) completed.complete(false)
                    }

                    override fun onError(utteranceId: String, errorCode: Int) {
                        if (utteranceId == id) completed.complete(false)
                    }
                }
                if (engine.setOnUtteranceProgressListener(listener) == TextToSpeech.ERROR ||
                    engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.ERROR ||
                    !completed.await()
                ) throw androidSpeechFailure()
            }
        }
    } finally {
        engine.stop()
        engine.shutdown()
    }
}

private fun androidSpeechFailure() = SpeechFailure(
    SpeechErrorCode.CONFIGURATION,
    AppStrings.get(R.string.speech_android_tts_unavailable, "系统语音播报不可用，请检查 Android 的文字转语音设置。"),
)
