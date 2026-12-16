package world.yemyat.slicepilot.repo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class MakerworldSignInTest {

    @Test
    fun cloudflareHtmlResponseTriggersCaptchaHandoff() {
        try {
            MakerworldApi.parseBambuLoginResponse(
                httpCode = 403,
                rawText = "<!DOCTYPE html><html><title>Attention Required! | Cloudflare</title></html>",
            )
            fail("Expected BambuCaptchaRequired")
        } catch (e: MakerworldApi.BambuCaptchaRequired) {
            assertTrue(e.message.orEmpty().contains("security check", ignoreCase = true))
        }
    }

    @Test
    fun jsonCaptchaErrorTriggersCaptchaHandoff() {
        try {
            MakerworldApi.parseBambuLoginResponse(
                httpCode = 400,
                rawText = """{"error":"Please complete the captcha verification first"}""",
            )
            fail("Expected BambuCaptchaRequired")
        } catch (_: MakerworldApi.BambuCaptchaRequired) {
            // expected
        }

        try {
            MakerworldApi.parseBambuLoginResponse(
                httpCode = 403,
                rawText = """{"error":"Access denied"}""",
            )
            fail("Expected BambuCaptchaRequired on HTTP 403")
        } catch (_: MakerworldApi.BambuCaptchaRequired) {
            // expected
        }
    }

    @Test
    fun verifyCodeAndTfaResponsesParseCorrectly() {
        try {
            MakerworldApi.parseBambuLoginResponse(
                httpCode = 200,
                rawText = """{"loginType":"verifyCode"}""",
            )
            fail("Expected BambuVerificationRequired")
        } catch (_: MakerworldApi.BambuVerificationRequired) {
            // expected
        }

        try {
            MakerworldApi.parseBambuLoginResponse(
                httpCode = 200,
                rawText = """{"loginType":"tfa","tfaKey":"tfa_abc_123"}""",
            )
            fail("Expected BambuTfaRequired")
        } catch (e: MakerworldApi.BambuTfaRequired) {
            assertEquals("tfa_abc_123", e.tfaKey)
        }

        try {
            MakerworldApi.parseBambuLoginResponse(
                httpCode = 200,
                rawText = """{"loginType":"tfa"}""",
            )
            fail("Expected BambuCaptchaRequired when tfaKey is missing")
        } catch (_: MakerworldApi.BambuCaptchaRequired) {
            // expected
        }
    }

    @Test
    fun accessTokenAndCookieExtractionWork() {
        val session =
            MakerworldApi.parseBambuLoginResponse(
                httpCode = 200,
                rawText = """{"accessToken":"tok_123","refreshToken":"ref_456","uidStr":"u789"}""",
            )
        assertEquals("tok_123", session.accessToken)
        assertEquals("ref_456", session.refreshToken)
        assertEquals("u789", session.uid)

        val token =
            MakerworldApi.extractCookieValue(
                listOf("foo=bar; Path=/", "token=abc.def.ghi; Path=/; HttpOnly; Secure"),
                "token",
            )
        assertEquals("abc.def.ghi", token)
        assertNull(MakerworldApi.extractCookieValue(listOf("foo=bar"), "token"))
    }

    @Test
    fun wrongPasswordThrowsPlainIoExceptionAndNonRetryableStopsBurst() {
        try {
            MakerworldApi.parseBambuLoginResponse(
                httpCode = 400,
                rawText = """{"error":"Invalid email or password"}""",
            )
            fail("Expected IOException")
        } catch (e: IOException) {
            assertFalse(e is MakerworldApi.BambuCaptchaRequired)
            assertEquals("Invalid email or password", e.message)
        }

        assertTrue(MakerworldApi.isNonRetryableLoginError("Too many login attempts"))
        assertTrue(MakerworldApi.isNonRetryableLoginError("Account locked"))
        assertFalse(MakerworldApi.isNonRetryableLoginError("decrypt failed"))
    }
}
