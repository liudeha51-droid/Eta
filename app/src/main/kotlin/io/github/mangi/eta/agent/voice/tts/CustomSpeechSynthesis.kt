package io.github.mangi.eta.agent.voice.tts

import io.github.mangi.eta.agent.voice.audio.SpeechHttp
import io.github.mangi.eta.agent.voice.audio.SpeechSegmentAudio
import io.github.mangi.eta.agent.voice.audio.speechBaseUrl
import io.github.mangi.eta.data.model.CustomTtsConfig
import org.json.JSONObject

/**
 * 调用 OpenAI `/v1/audio/speech` 兼容网关合成 24kHz 单声道 16-bit PCM 语音流。
 */
internal suspend fun synthesizeCustom(
    config: CustomTtsConfig,
    key: String,
    text: String,
    onAudio: (ByteArray) -> Unit,
) {
    val base = speechBaseUrl(config.baseUrl)
    val endpoint = if (base.endsWith("/v1")) "$base/audio/speech" else "$base/v1/audio/speech"
    val body = JSONObject()
        .put("model", config.model.trim().ifEmpty { "tts-1" })
        .put("input", text)
        .put("voice", config.voice.trim())
        .put("response_format", "pcm")
        .put("speed", config.speed.toDouble())
    val request = SpeechHttp.jsonRequest(endpoint, key, body).build()
    SpeechHttp.read(request) { response ->
        val audio = SpeechSegmentAudio(onAudio)
        val source = response.body.source()
        val buffer = ByteArray(8192)
        while (true) {
            val read = source.read(buffer)
            if (read < 0) break
            if (read > 0) {
                audio.write(buffer.copyOf(read))
            }
        }
        audio.end(completed = true)
    }
}
