package io.github.mangi.eta.agent.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AntigravityLoginOutputTest {
    @Test
    fun assemblesGoogleAuthorizationUrlAcrossOutputChunks() {
        val output = AntigravityLoginOutput()
        output.append("Open this link:\r\n  \u001b[32mhttps://accounts.google".toByteArray())
        assertNull(output.authorizationUrl.value)
        output.append(".com/o/oauth2/auth?state=fixture%2B123\u001b[0m\r\n".toByteArray())
        assertEquals(
            "https://accounts.google.com/o/oauth2/auth?state=fixture%2B123",
            output.authorizationUrl.value,
        )
        output.reset()
        assertNull(output.authorizationUrl.value)
    }

    @Test
    fun ignoresSetupUrlsAndOtherHosts() {
        val output = AntigravityLoginOutput()
        output.append("https://antigravity.google/cli/install.sh\r\n".toByteArray())
        output.append("https://accounts.google.com.other.example/o/oauth2/auth?state=fixture\r\n".toByteArray())
        assertNull(output.authorizationUrl.value)
    }
}
