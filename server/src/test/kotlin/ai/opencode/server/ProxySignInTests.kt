package ai.opencode.server

import ai.opencode.core.testing.TestIsolationRule
import ai.opencode.server.live.requestHealth
import ai.opencode.server.testing.WireFixture
import ai.opencode.server.testing.WireFixture.Reply
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test

/**
 * A reverse proxy in front of the server: the session cookie its sign-in page leaves, and the
 * sign-in page it answers with when that session is missing or expired.
 */
class ProxySignInTests {
    @get:Rule val isolation = TestIsolationRule()

    @Test
    fun proxy_cookie_goes_to_own_origins() {
        val server = OpenCodeServer(
            url = "https://studio.example:4096", username = "opencode", password = "",
            proxyCookie = "authelia_session=abc",
        )
        val own = server.authorize(Request.Builder().url("https://studio.example:4096/api/info")).build()
        assertEquals("authelia_session=abc", own.header("Cookie"))
        // Another host never sees it, whatever the request.
        val elsewhere = server.authorize(Request.Builder().url("https://images.example/a.png")).build()
        assertNull(elsewhere.header("Cookie"))
    }

    @Test
    fun proxy_cookie_merges_with_a_set_cookie() {
        val server = OpenCodeServer(
            url = "https://studio.example:4096", username = "opencode", password = "",
            headers = listOf(OpenCodeServer.Header("Cookie", "theme=dark")),
            proxyCookie = "authelia_session=abc",
        )
        val request = server.authorize(Request.Builder().url("https://studio.example:4096/api/info")).build()
        assertEquals("theme=dark; authelia_session=abc", request.header("Cookie"))
    }

    @Test
    fun requests_carry_the_proxy_cookie() = runTest {
        val fixture = WireFixture { Reply.Json(200, """{"version":"2.4.2","pid":41}""") }
        try {
            requestHealth(fixture.server.copy(proxyCookie = "authelia_session=abc"))
            assertEquals("authelia_session=abc", fixture.requests.single().header("Cookie"))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun a_sign_in_page_is_reported() = runTest {
        val fixture = WireFixture {
            Reply.Json(
                200,
                "<!doctype html><html><title>Sign in</title></html>",
                mapOf("Content-Type" to "text/html; charset=utf-8"),
            )
        }
        try {
            val error = failureOf { requestHealth(fixture.server) }
            assertTrue(error.proxySignInRequired)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun a_redirect_is_reported() = runTest {
        val fixture = WireFixture {
            Reply.Json(302, "", mapOf("Location" to "https://auth.example/?rd=https%3A%2F%2Fstudio.example"))
        }
        try {
            val error = failureOf { requestHealth(fixture.server) }
            assertTrue(error.proxySignInRequired)
        } finally {
            fixture.close()
        }
    }

    private suspend fun failureOf(block: suspend () -> Unit): OpenCodeClientError {
        try {
            block()
        } catch (error: OpenCodeClientError) {
            return error
        }
        fail("Expected an OpenCodeClientError")
        throw AssertionError("unreachable")
    }
}
