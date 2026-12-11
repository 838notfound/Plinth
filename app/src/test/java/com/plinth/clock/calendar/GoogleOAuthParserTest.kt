package com.plinth.clock.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleOAuthParserTest {

    @Test
    fun parseClientCredentialsJson_readsDesktopInstalledBlock() {
        val json = """
            {
              "installed": {
                "client_id": "123456.apps.googleusercontent.com",
                "project_id": "plinth-test",
                "auth_uri": "https://accounts.google.com/o/oauth2/auth",
                "token_uri": "https://oauth2.googleapis.com/token",
                "client_secret": "GOCSPX-secretValue",
                "redirect_uris": ["http://localhost"]
              }
            }
        """.trimIndent()
        val parsed = GoogleOAuthParser.parseClientCredentialsJson(json)
        assertNotNull(parsed)
        assertEquals("123456.apps.googleusercontent.com", parsed?.clientId)
        assertEquals("GOCSPX-secretValue", parsed?.clientSecret)
    }

    @Test
    fun parseClientCredentialsJson_rejectsMissingFields() {
        assertNull(GoogleOAuthParser.parseClientCredentialsJson("""{"installed":{"client_id":"abc"}}"""))
        assertNull(GoogleOAuthParser.parseClientCredentialsJson("not json"))
    }

    @Test
    fun extractCodeFromUserInput_handlesLoopbackUrlAndStateValidation() {
        val url = "http://127.0.0.1:49152/callback?state=xyz123&code=4%2F0AfJohXmTestCode&scope=email"
        val ok = GoogleOAuthParser.extractCodeFromUserInput(url, expectedState = "xyz123")
        assertTrue(ok.isSuccess)
        assertEquals("4/0AfJohXmTestCode", ok.getOrNull())

        val mismatch = GoogleOAuthParser.extractCodeFromUserInput(url, expectedState = "different")
        assertTrue(mismatch.isFailure)

        val rawCode = GoogleOAuthParser.extractCodeFromUserInput("4/rawCodeOnly", expectedState = "xyz123")
        assertTrue(rawCode.isSuccess)
        assertEquals("4/rawCodeOnly", rawCode.getOrNull())
    }

    @Test
    fun computePkceS256Challenge_matchesRfc7636Vector() {
        // RFC 7636 Appendix B test vector
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val expected = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        assertEquals(expected, GoogleOAuthParser.computePkceS256Challenge(verifier))
    }
}
