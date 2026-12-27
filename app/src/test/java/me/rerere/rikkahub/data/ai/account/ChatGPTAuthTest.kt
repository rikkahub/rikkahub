package me.rerere.rikkahub.data.ai.account

import me.rerere.ai.provider.ChatGPTRegistration
import me.rerere.ai.provider.OAuthCredential
import me.rerere.ai.provider.ProviderSetting
import me.rerere.oauth.OAuthHttpClient
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ChatGPTAuthTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val signer = TestJwtSigner()
    private val registration =
        ChatGPTRegistration(clientId = "oaiapp_1", subject = "user-1", email = "user@example.com")

    private fun authorizationUrl(registration: ChatGPTRegistration?): HttpUrl =
        OAuthHttpClient(OkHttpClient()).buildAuthorizationUrl(
            ChatGPTAuth.authorizationRequest(
                registration = registration,
                hostId = "urn:uuid:host",
                pkce = OAuthHttpClient.Pkce(verifier = "v", challenge = "c"),
                state = "s",
                nonce = "n",
                redirectUri = "http://127.0.0.1:1455/auth/callback",
            )
        ).toHttpUrl()

    @Test
    fun `first sign in registers under the app name`() {
        val url = authorizationUrl(registration = null)

        assertEquals("https://auth.openai.com/api/accounts/authorize", url.newBuilder().query(null).build().toString())
        assertEquals(
            mapOf(
                "response_type" to "code",
                "client_id" to "dynamic_agent_client",
                "redirect_uri" to "http://127.0.0.1:1455/auth/callback",
                "code_challenge" to "c",
                "code_challenge_method" to "S256",
                "state" to "s",
                "scope" to "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct",
                "resource" to "https://api.openai.com/v1",
                "nonce" to "n",
                "ext_agent_host_id" to "urn:uuid:host",
                "agent_name_hint" to "RikkaHub",
            ),
            url.queryParameterNames.associateWith { url.queryParameter(it) },
        )
    }

    @Test
    fun `later sign in reuses the issued client`() {
        val url = authorizationUrl(registration)

        assertEquals("oaiapp_1", url.queryParameter("client_id"))
        assertEquals("user@example.com", url.queryParameter("login_hint"))
        assertNull(url.queryParameter("agent_name_hint"))
        assertNull(url.queryParameter("prompt"))
    }

    @Test
    fun `consent is requested again after plan usage was declined`() {
        assertEquals(
            "consent",
            authorizationUrl(registration.copy(planUsageGranted = false)).queryParameter("prompt"),
        )
    }

    @Test
    fun `plan usage follows the granted scopes`() {
        fun granted(scope: String?, accessToken: String = "opaque") = ChatGPTAuth.isPlanUsageGranted(
            OAuthHttpClient.TokenResponse(accessToken = accessToken, scope = scope)
        )

        assertTrue(granted("openid chatgpt.tokens.use.direct email"))
        assertFalse(granted("openid email"))
        assertFalse(granted(null))
        assertTrue(granted(null, signer.sign("""{"scope":"openid chatgpt.tokens.use.direct"}""")))
    }

    @Test
    fun `id token is verified`() {
        fun claims(
            iss: String = "https://auth.openai.com",
            aud: String = "\"oaiapp_1\"",
            nonce: String = "n",
            exp: Long = 2_000,
        ) = """{"iss":"$iss","aud":$aud,"nonce":"$nonce","exp":$exp,"sub":"user-1"}"""

        fun verify(token: String) = runCatching {
            ChatGPTAuth.verifyIdToken(token, signer.jwks, clientId = "oaiapp_1", nonce = "n", now = 1_000_000L)
        }

        assertEquals("user-1", verify(signer.sign(claims())).getOrThrow().claimString("sub"))
        assertTrue(verify(signer.sign(claims(aud = """["other","oaiapp_1"]"""))).isSuccess)
        assertTrue(verify(signer.sign(claims(iss = "https://evil.example.com"))).isFailure)
        assertTrue(verify(signer.sign(claims(aud = "\"other\""))).isFailure)
        assertTrue(verify(signer.sign(claims(nonce = "other"))).isFailure)
        assertTrue(verify(signer.sign(claims(exp = 100))).isFailure)
        // 同一个 kid、不同的私钥
        assertTrue(verify(TestJwtSigner().sign(claims())).isFailure)
        // 改了内容，签名不变
        val (header, _, signature) = signer.sign(claims(nonce = "other")).split('.')
        val payload = signer.sign(claims()).split('.')[1]
        assertTrue(verify("$header.$payload.$signature").isFailure)
        assertTrue(verify(signer.sign(claims(), alg = "none")).isFailure)
    }

    @Test
    fun `refresh keeps the refresh token when no replacement is returned`() {
        val credential = ChatGPTAuth.toCredential(
            token = OAuthHttpClient.TokenResponse(accessToken = "access", expiresIn = 3600),
            registration = registration,
            previousRefreshToken = "old-refresh",
            now = 1_000L,
        )

        assertEquals(
            OAuthCredential(
                accessToken = "access",
                refreshToken = "old-refresh",
                expiresAt = 3_601_000L,
                accountId = "user-1",
                email = "user@example.com",
            ),
            credential,
        )
    }

    @Test
    fun `host id is generated once per device`() {
        val file = File(temp.root, "host")

        val hostId = ChatGPTAuth.loadHostId(file)

        assertTrue(hostId.matches(Regex("urn:uuid:[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")))
        assertEquals(hostId, ChatGPTAuth.loadHostId(file))
        assertNotEquals(hostId, ChatGPTAuth.loadHostId(File(temp.root, "other")))
    }

    @Test
    fun `malformed jwt yields null payload`() {
        assertNull(decodeJwtPayload("not-a-jwt"))
        assertNull(decodeJwtPayload("a.!!!.c"))
    }

    @Test
    fun `ui edits keep the stored credential and registration`() {
        val stored = ProviderSetting.ChatGPT(
            credential = OAuthCredential(accessToken = "rotated"),
            registration = registration,
        )
        val edited = stored.copy(
            name = "Renamed",
            credential = OAuthCredential(accessToken = "stale"),
            registration = null,
        )

        assertEquals(stored.copy(name = "Renamed"), edited.preserveCredential(stored))
    }

    @Test
    fun `preserveCredential leaves api key providers untouched`() {
        val provider = ProviderSetting.OpenAI(apiKey = "key")

        assertSame(provider, provider.preserveCredential(ProviderSetting.OpenAI()))
    }
}
