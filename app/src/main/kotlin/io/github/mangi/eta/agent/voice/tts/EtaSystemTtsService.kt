package io.github.mangi.eta.agent.voice.tts

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import io.github.mangi.eta.agent.voice.audio.validateSpeechSettings
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.data.model.SpeechCredentials
import io.github.mangi.eta.data.model.SpeechSettings
import io.github.mangi.eta.data.model.TtsProvider
import io.github.mangi.eta.data.repository.SpeechSettingsRepository
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * 将 Eta 中配置好的语音合成后端（如 DeepSeek/Gemini 自定义网关或兼容服务）暴露为 Android 系统级 TTS 引擎，
 * 使系统“文字转语音输出”及其他应用也能统一使用用户设置的自定义声线。
 */
internal class EtaSystemTtsService : TextToSpeechService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var stopRequested = false

    override fun onDestroy() {
        stopRequested = true
        activeJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int {
        val normLang = lang.orEmpty().lowercase(Locale.ROOT)
        val normCountry = country.orEmpty().uppercase(Locale.ROOT)
        return when (normLang) {
            "zh", "zho", "cmn" -> when (normCountry) {
                "CN", "CHN", "TW", "TWN", "HK", "HKG" -> TextToSpeech.LANG_COUNTRY_AVAILABLE
                else -> TextToSpeech.LANG_AVAILABLE
            }
            "en", "eng" -> when (normCountry) {
                "US", "USA", "GB", "GBR" -> TextToSpeech.LANG_COUNTRY_AVAILABLE
                else -> TextToSpeech.LANG_AVAILABLE
            }
            else -> TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    override fun onGetLanguage(): Array<String> = arrayOf("zho", "CHN", "")

    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int =
        onIsLanguageAvailable(lang, country, variant)

    override fun onGetVoices(): MutableList<Voice> = mutableListOf(
        Voice(
            VOICE_ZH_CN,
            Locale.SIMPLIFIED_CHINESE,
            Voice.QUALITY_VERY_HIGH,
            Voice.LATENCY_NORMAL,
            true,
            emptySet(),
        ),
        Voice(
            VOICE_EN_US,
            Locale.US,
            Voice.QUALITY_VERY_HIGH,
            Voice.LATENCY_NORMAL,
            true,
            emptySet(),
        ),
    )

    override fun onIsValidVoiceName(voiceName: String?): Int =
        if (voiceName == VOICE_ZH_CN || voiceName == VOICE_EN_US) {
            TextToSpeech.SUCCESS
        } else {
            TextToSpeech.ERROR
        }

    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String {
        val normLang = lang.orEmpty().lowercase(Locale.ROOT)
        return if (normLang == "en" || normLang == "eng") VOICE_EN_US else VOICE_ZH_CN
    }

    override fun onStop() {
        stopRequested = true
        activeJob?.cancel()
    }

    override fun onSynthesizeText(request: SynthesisRequest?, callback: SynthesisCallback?) {
        if (callback == null) return
        stopRequested = false
        val rawText = request?.charSequenceText?.toString().orEmpty()
        val readable = SpeechText.readable(rawText).ifBlank { rawText.trim() }
        if (readable.isBlank()) {
            callback.start(SAMPLE_RATE_HZ, AudioFormat.ENCODING_PCM_16BIT, 1)
            callback.done()
            return
        }

        // 1. 优先命中离线预置“大肥鱼”语音包，0 延迟直接本地解码播放
        DaFeiYuOfflinePack.findExactOrClose(applicationContext, readable)?.let { hit ->
            if (streamPackEntry(hit, callback)) return
        }

        // 2. 未命中的动态长句优先尝试已配置好的在线 TTS 网关（大肥鱼 CUDA / 云端接口）
        var audioStarted = false
        var networkOrConfigError = false
        val job = serviceScope.launch {
            val target = resolveRemoteTtsTarget()
            if (target == null) {
                networkOrConfigError = true
                return@launch
            }
            val (settings, secrets) = target
            val chunks = SpeechText.chunks(readable)
            for (chunk in chunks) {
                if (stopRequested || !isActive) break
                synthesizeSpeech(settings, secrets, chunk) { bytes ->
                    if (stopRequested || bytes.isEmpty()) return@synthesizeSpeech
                    if (!audioStarted) {
                        val started = callback.start(SAMPLE_RATE_HZ, AudioFormat.ENCODING_PCM_16BIT, 1)
                        if (started != TextToSpeech.SUCCESS) {
                            throw CancellationException("SynthesisCallback.start rejected: $started")
                        }
                        audioStarted = true
                    }
                    writePcmChunks(callback, bytes)
                }
            }
        }
        activeJob = job

        try {
            runBlocking { job.join() }
            val cancelled = job.isCancelled || stopRequested
            if (!cancelled && audioStarted) {
                callback.done()
                return
            }
            if (!cancelled && !audioStarted) {
                // 3. 离线或未配网关时，兜底播放最接近的本地预设语音包条目
                DaFeiYuOfflinePack.findOfflineFallback(applicationContext, readable)?.let { fallback ->
                    if (streamPackEntry(fallback, callback)) return
                }
                callback.error(if (networkOrConfigError) TextToSpeech.ERROR_NETWORK else TextToSpeech.ERROR_NOT_INSTALLED_YET)
            } else {
                if (audioStarted) callback.done() else callback.error()
            }
        } catch (t: Throwable) {
            if (t !is CancellationException) {
                AndroidAgentLogger.warn("$TAG: System TTS synthesis failed: ${t.message}")
            }
            if (!audioStarted && !stopRequested) {
                DaFeiYuOfflinePack.findOfflineFallback(applicationContext, readable)?.let { fallback ->
                    if (streamPackEntry(fallback, callback)) return
                }
            }
            if (!audioStarted) {
                callback.error(TextToSpeech.ERROR_NETWORK)
            } else {
                callback.done()
            }
        } finally {
            if (activeJob === job) {
                activeJob = null
            }
        }
    }

    private fun streamPackEntry(entry: DaFeiYuOfflinePack.Entry, callback: SynthesisCallback): Boolean {
        var started = false
        val ok = DaFeiYuOfflinePack.decodeToPcm(
            context = applicationContext,
            entry = entry,
            stopRequested = { stopRequested },
            onFormat = { sr, ch ->
                val res = callback.start(sr, AudioFormat.ENCODING_PCM_16BIT, ch)
                started = res == TextToSpeech.SUCCESS
                started
            },
            onPcm = { bytes ->
                writePcmChunks(callback, bytes)
                !stopRequested
            },
        )
        if (started) {
            callback.done()
        }
        return ok || started
    }

    private fun writePcmChunks(callback: SynthesisCallback, bytes: ByteArray) {
        val maxSize = maxOf(2, (callback.maxBufferSize / 2) * 2)
        var offset = 0
        while (offset < bytes.size && !stopRequested) {
            val remaining = bytes.size - offset
            val len = if (remaining <= maxSize) remaining else maxSize
            val alignedLen = if (len > 1 && len % 2 != 0) len - 1 else len
            val result = callback.audioAvailable(bytes, offset, alignedLen)
            if (result != TextToSpeech.SUCCESS) {
                stopRequested = true
                return
            }
            offset += alignedLen
        }
    }

    private suspend fun resolveRemoteTtsTarget(): Pair<SpeechSettings, SpeechCredentials>? {
        val rawSettings = SpeechSettingsRepository.settings()
        val rawSecrets = SpeechSettingsRepository.credentials(applicationContext)
        val hasDeepSeekProvider = SpeechSettingsRepository.deepSeekProviderCredentials() != null
        val hasGeminiProvider = SpeechSettingsRepository.geminiVoiceProvider() != null

        val candidates = buildList {
            if (rawSettings.tts != TtsProvider.NONE && rawSettings.tts != TtsProvider.ANDROID) {
                add(rawSettings.tts)
            }
            listOf(
                TtsProvider.CUSTOM,
                TtsProvider.DEEPSEEK,
                TtsProvider.GEMINI,
                TtsProvider.QWEN,
                TtsProvider.DOUBAO,
                TtsProvider.MINIMAX,
                TtsProvider.MIMO,
            ).forEach { provider ->
                if (provider !in this) add(provider)
            }
        }

        for (provider in candidates) {
            val (resolvedSettings, resolvedSecrets) = SpeechSettingsRepository.resolveVoiceProviders(
                rawSettings.copy(tts = provider),
                rawSecrets,
            )
            val valid = runCatching {
                validateSpeechSettings(
                    resolvedSettings,
                    resolvedSecrets,
                    synthesis = true,
                    hasProviderDeepSeekKey = hasDeepSeekProvider,
                    hasGeminiVoiceProvider = hasGeminiProvider,
                )
            }.isSuccess
            if (valid) return resolvedSettings to resolvedSecrets
        }
        return null
    }

    private companion object {
        const val TAG = "EtaSystemTtsService"
        const val SAMPLE_RATE_HZ = 24_000
        const val VOICE_ZH_CN = "eta-cloud-zh-cn"
        const val VOICE_EN_US = "eta-cloud-en-us"
    }
}
