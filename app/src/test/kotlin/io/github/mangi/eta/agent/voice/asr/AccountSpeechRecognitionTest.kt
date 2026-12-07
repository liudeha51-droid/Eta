package io.github.mangi.eta.agent.voice.asr

import io.github.mangi.eta.agent.voice.audio.SpeechFailure
import io.github.mangi.eta.data.provider.ProviderConnectionProfile
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountSpeechRecognitionTest {
    @Test
    fun geminiSendsInlineWavToItsOfficialEndpointWithoutStoringTheInteraction() {
        val request = geminiDictationRequest("fixture", byteArrayOf(1, 2, 3))
        assertEquals("https://generativelanguage.googleapis.com/v1beta/interactions", request.url.toString())
        assertEquals("fixture", request.header("x-goog-api-key"))
        val body = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        val audio = body.getJSONArray("input").getJSONObject(1)
        assertEquals("audio/wav", audio.getString("mime_type"))
        assertEquals("AQID", audio.getString("data"))
        assertFalse(body.getBoolean("store"))
    }

    @Test
    fun geminiUsesOnlyCompletedModelOutputForTheTranscript() {
        val interaction = JSONObject(
            """{"status":"completed","steps":[
                {"type":"thought","content":[{"type":"text","text":"internal"}]},
                {"type":"model_output","content":[{"type":"text","text":"你好"}]}
            ]}""",
        )
        assertEquals("你好", geminiDictationTranscript(interaction))
        assertThrows(SpeechFailure::class.java) {
            geminiDictationTranscript(interaction.put("status", "failed"))
        }
    }

    @Test
    fun codexUsesMultipartAndOnlyAllowsTheExactChatGptDictationTarget() {
        val request = codexDictationRequest(byteArrayOf(1, 2, 3))
        val profile = ProviderConnectionProfile.OPENAI_CODEX
        assertEquals("https://chatgpt.com/backend-api/transcribe", request.url.toString())
        assertNull(request.header("Authorization"))
        profile.requireRequestTarget(request.url)
        assertThrows(IllegalArgumentException::class.java) {
            profile.requireRequestTarget("https://chatgpt.com/backend-api/transcribe?redirect=1".toHttpUrl())
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProviderConnectionProfile.XAI_GROK.requireRequestTarget(request.url)
        }
        val payload = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
        assertTrue(payload.contains("name=\"file\"; filename=\"audio.wav\""))
    }

    @Test
    fun autoSendWaitsForSpeechAndAFullPause() {
        val detector = DictationEndpoint(pauseMs = 2_000)
        assertFalse(detector.sample(0f, 5_000))
        assertFalse(detector.sample(0.5f, 5_500))
        assertFalse(detector.sample(0f, 7_000))
        assertFalse(detector.sample(0.5f, 7_400))
        assertFalse(detector.sample(0f, 9_399))
        assertTrue(detector.sample(0f, 9_400))
    }
}
