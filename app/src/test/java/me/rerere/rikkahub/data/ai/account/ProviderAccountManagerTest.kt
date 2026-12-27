package me.rerere.rikkahub.data.ai.account

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.rerere.ai.provider.ChatGPTRegistration
import me.rerere.ai.provider.OAuthCredential
import me.rerere.ai.provider.ProviderSetting
import me.rerere.oauth.OAuthCallback
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.chatGPTAccountsFor
import me.rerere.rikkahub.data.datastore.withoutChatGPTCredentials
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ProviderAccountManagerTest {
    @get:Rule
    val temp = TemporaryFolder()

    @get:Rule
    val timeout: Timeout = Timeout.seconds(30)

    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val appScope = AppScope()

    // 刷新请求到达令牌端点后卡住，直到测试放行
    private val requestArrived = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private val client = OkHttpClient.Builder()
        .addInterceptor { chain ->
            requests += chain.request()
            requestArrived.countDown()
            release.await(10, TimeUnit.SECONDS)
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("")
                .body(
                    """{"access_token":"new-access","refresh_token":"new-refresh","expires_in":3600}"""
                        .toResponseBody("application/json".toMediaType())
                )
                .build()
        }
        .build()

    @After
    fun tearDown() = runBlocking {
        appScope.coroutineContext.job.cancelAndJoin()
        storeScope.coroutineContext.job.cancelAndJoin()
    }

    private val provider = ProviderSetting.ChatGPT(
        credential = OAuthCredential(
            accessToken = "old-access",
            refreshToken = "old-refresh",
            expiresAt = 1L, // 早已过期，一取凭据就会刷新
            accountId = "account",
        ),
        registration = ChatGPTRegistration(clientId = "oaiapp_1", subject = "account"),
    )

    private suspend fun createStore(): SettingsStore {
        val store = SettingsStore(
            PreferenceDataStoreFactory.create(scope = storeScope) { File(temp.root, "settings.preferences_pb") },
            storeScope,
        )
        store.awaitLoaded()
        store.update { it.copy(providers = it.providers + provider) }
        return store
    }

    private fun SettingsStore.credential(): OAuthCredential? =
        (settingsFlow.value.providers.find { it.id == provider.id } as ProviderSetting.ChatGPT).credential

    @Test
    fun `refresh that already started is saved even if the caller is cancelled`() = runBlocking {
        val store = createStore()
        val manager = ProviderAccountManager(store, appScope, client)

        val caller = launch(Dispatchers.Default) { manager.getCredential(provider, rejectedAccessToken = null) }
        assertTrue(withContext(Dispatchers.IO) { requestArrived.await(10, TimeUnit.SECONDS) })
        // 服务端已经收到刷新请求（旧 refresh token 作废），这时调用方被取消，比如停止生成
        caller.cancelAndJoin()
        release.countDown()

        val saved = withTimeout(10_000) {
            store.settingsFlow
                .map { settings ->
                    (settings.providers.find { it.id == provider.id } as ProviderSetting.ChatGPT).credential
                }
                .first { it?.refreshToken == "new-refresh" }
        }
        assertEquals("new-access", saved?.accessToken)
        assertEquals("account", saved?.accountId)
    }

    @Test
    fun `refresh result is dropped if the user signs out meanwhile`() = runBlocking {
        val store = createStore()
        val manager = ProviderAccountManager(store, appScope, client)

        val caller = async(Dispatchers.Default) {
            runCatching { manager.getCredential(provider, rejectedAccessToken = null) }
        }
        assertTrue(withContext(Dispatchers.IO) { requestArrived.await(10, TimeUnit.SECONDS) })
        val logout = async(Dispatchers.Default) { manager.logout(provider.id) }
        // 撤销请求还卡着，本地已经退出
        withTimeout(10_000) { store.settingsFlow.first { store.credential() == null } }
        release.countDown()

        assertTrue(caller.await().isFailure)
        assertTrue(logout.await())
        assertNull(store.credential())
        // 旧的 refresh token 已经被轮换掉，要撤销的是刷新得到的新 token
        assertEquals("new-refresh", form("/api/accounts/oauth/revoke")["token"])
    }

    private val signer = TestJwtSigner()
    private val requests = CopyOnWriteArrayList<Request>()

    /** 假授权服务器，[revokeCode] 是撤销接口的状态码 */
    private fun authServer(
        scope: String = "openid chatgpt.tokens.use.direct",
        clientId: String = "oaiapp_1",
        subject: String = "account",
        revokeCode: Int = 200,
        tokenCode: Int = 200,
    ) = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request().also { requests += it }
        val idToken = signer.sign(
            """{"iss":"https://auth.openai.com","aud":"$clientId","nonce":"nonce","sub":"$subject",
                "email":"user@example.com","exp":${System.currentTimeMillis() / 1000 + 3600}}"""
        )
        val (code, body) = when (request.url.encodedPath) {
            "/.well-known/jwks.json" -> 200 to signer.jwks.toString()
            "/api/accounts/oauth/revoke" -> revokeCode to ""
            else -> tokenCode to """{"access_token":"access","refresh_token":"refresh","expires_in":3600,
                "id_token":"$idToken","scope":"$scope"}"""
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }.build()

    private suspend fun ProviderAccountManager.complete(
        callbackClientId: String?,
        registration: ChatGPTRegistration? = null,
    ) = completeChatGPTLogin(
        callback = OAuthCallback("code", "state", null, null, callbackClientId),
        registration = registration,
        codeVerifier = "verifier",
        nonce = "nonce",
        redirectUri = "http://127.0.0.1:1455/auth/callback",
    )

    private fun form(path: String): Map<String, String> {
        val body = requests.last { it.url.encodedPath == path }.body as FormBody
        return (0 until body.size).associate { body.name(it) to body.value(it) }
    }

    @Test
    fun `first login exchanges the code with the issued client id`() = runBlocking {
        val login = ProviderAccountManager(createStore(), appScope, authServer()).complete("oaiapp_1")

        assertEquals("access", login.credential?.accessToken)
        assertEquals("user@example.com", login.credential?.email)
        assertEquals(ChatGPTRegistration("oaiapp_1", "account", "user@example.com"), login.registration)
        assertEquals(
            mapOf(
                "grant_type" to "authorization_code",
                "code" to "code",
                "redirect_uri" to "http://127.0.0.1:1455/auth/callback",
                "client_id" to "oaiapp_1",
                "code_verifier" to "verifier",
                "resource" to "https://api.openai.com/v1",
            ),
            form("/api/accounts/oauth/token"),
        )
    }

    @Test
    fun `login is rejected without an issued client or with a different account`() = runBlocking {
        val store = createStore()
        val manager = ProviderAccountManager(store, appScope, authServer())
        val other = ChatGPTRegistration(clientId = "oaiapp_1", subject = "someone-else")

        assertTrue(runCatching { manager.complete(null) }.isFailure)
        assertTrue(runCatching { manager.complete("dynamic_agent_client") }.isFailure)
        assertTrue(runCatching { manager.complete("oaiapp_2", provider.registration) }.isFailure)
        assertTrue(runCatching { manager.complete(null, other) }.isFailure)
        // 重新登录时回调可以不带 client_id
        assertEquals("access", manager.complete(null, provider.registration).credential?.accessToken)
    }

    @Test
    fun `client issued before a failed login is reused on retry`() = runBlocking {
        val store = createStore()

        val failed = runCatching {
            ProviderAccountManager(
                store,
                appScope,
                authServer(clientId = "oaiapp_2", tokenCode = 503)
            ).complete("oaiapp_2")
        }

        assertTrue(failed.isFailure)
        val issued = store.settingsFlow.value.chatGPTAccountsFor(ProviderSetting.ChatGPT())
            .single { it.clientId == "oaiapp_2" }
        // 重试时用签发过的 client_id，登录成功后补全账号信息
        val login = ProviderAccountManager(store, appScope, authServer(clientId = "oaiapp_2")).complete(null, issued)
        assertEquals(ChatGPTRegistration("oaiapp_2", "account", "user@example.com"), login.registration)
    }

    @Test
    fun `registrations outlive the provider and are offered to new ones`() = runBlocking {
        val store = createStore()
        val other = ChatGPTRegistration(clientId = "oaiapp_2", subject = "other")
        store.update { it.copy(providers = it.providers + ProviderSetting.ChatGPT(registration = other)) }

        store.update { settings ->
            settings.copy(providers = settings.providers.filterNot { it is ProviderSetting.ChatGPT })
        }

        val settings = store.settingsFlow.value
        assertEquals(listOf(other, provider.registration), settings.chatGPTAccountsFor(ProviderSetting.ChatGPT()))
        // 提供商自己上次用的账号优先
        assertEquals(listOf(provider.registration, other), settings.chatGPTAccountsFor(provider))
    }

    @Test
    fun `login without plan usage keeps only the registration`() = runBlocking {
        val login = ProviderAccountManager(createStore(), appScope, authServer(scope = "openid email"))
            .complete("oaiapp_1")

        assertNull(login.credential)
        assertFalse(login.registration.planUsageGranted)
        assertEquals("refresh", form("/api/accounts/oauth/revoke")["token"])
    }

    @Test
    fun `refresh uses the issued client id`() = runBlocking {
        val manager = ProviderAccountManager(createStore(), appScope, authServer())

        assertEquals("access", manager.getCredential(provider, rejectedAccessToken = null).accessToken)
        assertEquals(
            mapOf(
                "grant_type" to "refresh_token",
                "refresh_token" to "old-refresh",
                "client_id" to "oaiapp_1",
                "resource" to "https://api.openai.com/v1",
            ),
            form("/api/accounts/oauth/token"),
        )
    }

    @Test
    fun `logout reports an unconfirmed revocation but still signs out`() = runBlocking {
        val store = createStore()
        val manager = ProviderAccountManager(store, appScope, authServer(revokeCode = 503))

        assertFalse(manager.logout(provider.id))
        assertNull(store.credential())
        assertEquals(3, requests.size)
        // 注册信息留着，下次登录沿用
        val saved = store.settingsFlow.value.providers.find { it.id == provider.id } as ProviderSetting.ChatGPT
        assertEquals(provider.registration, saved.registration)
    }

    @Test
    fun `codex credentials from older versions are dropped`() = runBlocking {
        val store = createStore()
        store.update { settings ->
            settings.copy(providers = settings.providers.map {
                if (it.id == provider.id) provider.copy(registration = null) else it
            })
        }

        assertNull(store.credential())
    }

    @Test
    fun `settings saved by older versions still load`() = runBlocking {
        // 旧版本落盘的格式：凭据里有已经删掉的 plan，没有 registration
        val stored = """[{"type":"chatgpt","id":"${provider.id}","enabled":false,"name":"My ChatGPT",
            "models":[{"modelId":"gpt-5.5","displayName":"GPT-5.5"}],
            "credential":{"accessToken":"a","refreshToken":"r","expiresAt":1,"accountId":"acc",
                "email":"user@example.com","plan":"plus"}}]"""
        val dataStore = PreferenceDataStoreFactory.create(scope = storeScope) {
            File(temp.root, "old.preferences_pb")
        }
        dataStore.edit { it[SettingsStore.PROVIDERS] = stored }

        val loaded = SettingsStore(dataStore, storeScope).awaitLoaded()

        val chatGPT = loaded.providers.find { it.id == provider.id } as ProviderSetting.ChatGPT
        assertEquals("My ChatGPT", chatGPT.name)
        assertFalse(chatGPT.enabled)
        assertEquals(listOf("gpt-5.5"), chatGPT.models.map { it.modelId })
        assertNull(chatGPT.credential)
    }

    @Test
    fun `chatgpt credential does not leave the device`() = runBlocking {
        val exported = createStore().settingsFlow.value.withoutChatGPTCredentials()

        val saved = exported.providers.find { it.id == provider.id } as ProviderSetting.ChatGPT
        assertNull(saved.credential)
        assertEquals(provider.registration, saved.registration)
    }
}
