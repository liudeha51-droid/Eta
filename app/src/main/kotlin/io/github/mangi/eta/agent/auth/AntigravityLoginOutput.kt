package io.github.mangi.eta.agent.auth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class AntigravityLoginOutput {
    private val mutableAuthorizationUrl = MutableStateFlow<String?>(null)
    val authorizationUrl = mutableAuthorizationUrl.asStateFlow()
    private var recentText = ""

    @Synchronized
    fun reset() {
        recentText = ""
        mutableAuthorizationUrl.value = null
    }

    @Synchronized
    fun append(bytes: ByteArray) {
        recentText = (recentText + bytes.toString(Charsets.UTF_8)).takeLast(8192)
        val plain = ANSI_ESCAPE.replace(recentText, "")
        AUTHORIZATION_URL.findAll(plain).lastOrNull()?.let { match ->
            mutableAuthorizationUrl.value = match.groupValues[1]
        }
    }

    private companion object {
        val ANSI_ESCAPE = Regex("\u001B\\[[0-?]*[ -/]*[@-~]")
        val AUTHORIZATION_URL = Regex("""(https://accounts\.google\.com/[A-Za-z0-9/%?=&+_.~:@,;!$#*-]+)(?=[\s)]|\u001B)""")
    }
}
