package io.github.mangi.eta.agent.voice.tts

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import io.github.mangi.eta.ui.MainActivity

/**
 * 响应 Android 系统 TTS 设置发起的 CHECK_TTS_DATA 探测，宣告内置离线语料与云端语音已就绪，
 * 使系统“文字转语音 -> 首选引擎”列表可正常识别并列出 Eta / 大肥鱼系统语音引擎。
 */
internal class EtaTtsCheckDataActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val result = Intent().apply {
            putStringArrayListExtra(
                TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES,
                arrayListOf("zho-CHN", "eng-USA"),
            )
            putStringArrayListExtra(
                TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES,
                arrayListOf(),
            )
        }
        setResult(TextToSpeech.Engine.CHECK_VOICE_DATA_PASS, result)
        finish()
    }
}

/**
 * 响应 Android 系统 TTS 设置的 INSTALL_TTS_DATA，引导用户进入 Eta 配置云端网关或离线语音包。
 */
internal class EtaTtsInstallDataActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_OK)
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
        finish()
    }
}
