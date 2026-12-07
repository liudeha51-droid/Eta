package io.github.mangi.eta.agent.voice.asr

/** Ends a recording after a pause, once the microphone has detected speech. */
internal class DictationEndpoint(private val pauseMs: Int) {
    private var lastSpeechAt: Long? = null

    fun sample(level: Float, nowMs: Long): Boolean {
        if (level >= MIN_SPEECH_LEVEL) lastSpeechAt = nowMs
        return lastSpeechAt?.let { nowMs - it >= pauseMs } ?: false
    }

    companion object {
        private const val MIN_SPEECH_LEVEL = 0.06f
    }
}
