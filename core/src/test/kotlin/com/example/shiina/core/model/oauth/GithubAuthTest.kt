package com.example.shiina.core.model.oauth

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress

class GithubAuthTest {
    private lateinit var server: MockWebServer
    private val http = OkHttpClient()

    // Bind to 127.0.0.1: MockWebServer's local hostname is not always localhost,
    // and OauthUrls only allows https + loopback hosts from the allowlist.
    @Before fun setUp() { server = MockWebServer().also { it.start(InetAddress.getByName("127.0.0.1"), 0) } }
    @After fun tearDown() { server.shutdown() }

    private val origin get() = "http://127.0.0.1:${server.port}"
    private val host get() = "127.0.0.1"

    private fun json(code: Int = 200, body: String) =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private fun github() = GithubAuth(
        http,
        issuerHosts = setOf(host),
        verifyHosts = setOf(host),
        deviceUrl = "$origin/login/device/code",
        tokenUrl = "$origin/login/oauth/access_token",
        userUrl = "$origin/user",
    )

    @Test fun deviceFlowReturnsLoginAndNeverLeaksSecrets() = runTest {
        val deviceSecret = "device-secret-SHOULD-NOT-LEAK"
        val access = "gho_ACCESSSECRET"
        var now = 5_000L
        val opened = mutableListOf<String>()
        server.enqueue(json(body = """{"device_code":"$deviceSecret","user_code":"ABCD-1234","verification_uri":"$origin/login/device","verification_uri_complete":"$origin/login/device?user_code=ABCD-1234","expires_in":900,"interval":1}"""))
        server.enqueue(json(400, """{"error":"authorization_pending"}"""))
        server.enqueue(json(body = """{"access_token":"$access","token_type":"bearer","scope":"repo workflow read:org"}"""))
        server.enqueue(json(body = """{"login":"octocat","id":1}"""))
        val session = github().signIn(
            openBrowser = { opened += it },
            onChallenge = { assertEquals("ABCD-1234", it.userCode) },
            sleep = { now += it },
            clock = { now },
        )
        assertEquals(GithubAuth.PROVIDER, session.provider)
        assertEquals("octocat", session.accountId)
        assertEquals("octocat", session.label)
        assertEquals(access, session.accessToken)
        assertEquals(GithubAuth.API_BASE, session.apiBase)
        assertEquals(listOf("repo", "workflow", "read:org"), session.scopes)
        assertTrue(opened.single().contains("user_code=ABCD-1234"))
        assertFalse(opened.single(), opened.single().contains(deviceSecret))
        assertFalse(opened.single(), opened.single().contains(access))
        // Device request carries the public client id + scopes; token poll carries the grant type.
        val deviceReq = server.takeRequest()
        assertTrue(deviceReq.body.readUtf8().contains(GithubAuth.CLIENT_ID))
        assertEquals(4, server.requestCount)
    }

    @Test fun beginFinishSplitWorksWithoutOpeningBrowser() = runTest {
        var now = 0L
        server.enqueue(json(body = """{"device_code":"dev","user_code":"WXYZ-9999","verification_uri":"$origin/login/device","expires_in":900,"interval":1}"""))
        server.enqueue(json(body = """{"access_token":"tok","scope":"repo"}"""))
        server.enqueue(json(body = """{"login":"hubber"}"""))
        val auth = github()
        val grant = auth.begin()
        assertEquals("WXYZ-9999", grant.challenge.userCode)
        assertEquals("$origin/login/device", grant.challenge.verificationUri)
        val session = auth.finish(grant, sleep = { now += it }, clock = { now })
        assertEquals("hubber", session.label)
        assertEquals("tok", session.accessToken)
    }

    @Test fun deniedFlowThrowsWithoutToken() = runTest {
        server.enqueue(json(body = """{"device_code":"dev","user_code":"CODE-1111","verification_uri":"$origin/login/device","expires_in":900,"interval":1}"""))
        server.enqueue(json(400, """{"error":"access_denied"}"""))
        val e = runCatching {
            github().signIn(openBrowser = {}, onChallenge = {}, sleep = {}, clock = { 0 })
        }.exceptionOrNull() as AccountSignInException
        assertEquals(AccountSignInFailure.Denied, e.reason)
        assertFalse(e.message.orEmpty(), e.message.orEmpty().contains("tok"))
    }
}
