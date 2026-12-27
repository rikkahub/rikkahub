package me.rerere.rikkahub.data.ai.account

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.provider.AccountCredentialProvider
import me.rerere.ai.provider.ChatGPTRegistration
import me.rerere.ai.provider.OAuthCredential
import me.rerere.ai.provider.ProviderSetting
import me.rerere.common.http.await
import me.rerere.oauth.CustomTabsOAuthAuthorizationLauncher
import me.rerere.oauth.OAuthCallback
import me.rerere.oauth.OAuthHttpClient
import me.rerere.oauth.OAuthLoopbackCallbackServer
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.withChatGPTRegistration
import me.rerere.rikkahub.utils.JsonInstant
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

private const val TAG = "ProviderAccountManager"

// 与 Codex CLI 一致：access token 过期前 5 分钟内就刷新
private const val TOKEN_REFRESH_LEEWAY_MS = 5 * 60_000L
private val AUTHORIZATION_TIMEOUT = 5.minutes
private const val REVOKE_ATTEMPTS = 3

sealed interface AccountLoginStatus {
    data object Authorizing : AccountLoginStatus

    /** 设备码登录：用户在浏览器里打开 [verificationUrl] 确认 [userCode] */
    data class DeviceCode(val userCode: String, val verificationUrl: String) : AccountLoginStatus

    data class Failed(val message: String) : AccountLoginStatus
}

/**
 * 管理账号型提供商（[ProviderSetting.Account]）的登录、token 刷新和凭据持久化。
 *
 * 凭据只由这里写回设置，界面编辑提供商时应保留设置里的最新凭据，见 [preserveCredential]。
 */
class ProviderAccountManager(
    private val settingsStore: SettingsStore,
    private val appScope: AppScope,
    private val client: OkHttpClient,
) : AccountCredentialProvider {
    // 走应用的 OkHttpClient，授权和刷新请求也能用上设置里的代理
    private val oauthClient = OAuthHttpClient(client)
    private val chatGPTCallbackServer = OAuthLoopbackCallbackServer(
        port = ChatGPTAuth.CALLBACK_PORT,
        callbackPath = ChatGPTAuth.CALLBACK_PATH,
        redirectHost = ChatGPTAuth.CALLBACK_HOST,
    )
    private val loginJobs = ConcurrentHashMap<Uuid, Job>()
    private val refreshLocks = ConcurrentHashMap<Uuid, Mutex>()

    // 刷新期间退出登录时没有写回的新 refresh token，由 logout 取走撤销。只在持有对应的 refreshLocks 时读写
    private val discardedRefreshTokens = ConcurrentHashMap<Uuid, String>()

    private val _loginStatus = MutableStateFlow<Map<Uuid, AccountLoginStatus>>(emptyMap())
    val loginStatus: StateFlow<Map<Uuid, AccountLoginStatus>> = _loginStatus.asStateFlow()

    /** [registration] 只对 ChatGPT 有效：要登录回去的账号，为 null 时会注册一个新的客户端 */
    fun startLogin(providerId: Uuid, context: Context, registration: ChatGPTRegistration? = null) {
        val provider = findAccount(providerId) ?: return
        loginJobs.remove(providerId)?.cancel()
        setStatus(providerId, AccountLoginStatus.Authorizing)
        val job = appScope.launch {
            try {
                when (provider) {
                    is ProviderSetting.ChatGPT -> {
                        val login = loginChatGPT(registration, context.applicationContext)
                        updateAccount(providerId) {
                            (it as ProviderSetting.ChatGPT)
                                .copy(credential = login.credential, registration = login.registration)
                        }
                        if (login.credential == null) {
                            error(context.getString(R.string.setting_provider_page_chatgpt_plan_not_granted))
                        }
                    }

                    is ProviderSetting.Grok -> {
                        val credential = loginGrok(providerId, context.applicationContext)
                        updateAccount(providerId) { it.withCredential(credential) }
                    }
                }
                setStatus(providerId, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Login failed for ${provider.name}", e)
                setStatus(
                    providerId,
                    AccountLoginStatus.Failed(e.message ?: e.javaClass.simpleName)
                )
            }
        }
        loginJobs[providerId] = job
        job.invokeOnCompletion { loginJobs.remove(providerId, job) }
    }

    fun cancelLogin(providerId: Uuid) {
        loginJobs.remove(providerId)?.cancel()
        setStatus(providerId, null)
    }

    /**
     * 退出登录。先清除本地凭据，之后的请求立刻就用不了了，再去撤销服务端的会话。
     *
     * 正在进行的刷新可能已经让服务端轮换了 refresh token，所以等它结束再撤销，有新的就撤销新的。
     *
     * 返回 false 表示本地已退出，但没能确认服务端的会话已撤销。
     */
    suspend fun logout(providerId: Uuid): Boolean {
        cancelLogin(providerId)
        // 读取和清除要在同一次更新里，否则中间写回的刷新结果会漏掉
        var account: ProviderSetting.Account? = null
        updateAccount(providerId) {
            account = it
            it.withCredential(null)
        }
        val chatGPT = account as? ProviderSetting.ChatGPT ?: return true
        val clientId = chatGPT.registration?.clientId ?: return true
        val refreshToken = chatGPT.credential?.refreshToken ?: return true
        // 本地已经没有这个 token 了，离开页面也要撤销完
        return appScope.async(Dispatchers.IO) {
            val latestToken = refreshLock(providerId).withLock { discardedRefreshTokens.remove(providerId) }
            revokeChatGPT(clientId, latestToken ?: refreshToken)
        }.await()
    }

    private fun refreshLock(providerId: Uuid): Mutex = refreshLocks.computeIfAbsent(providerId) { Mutex() }

    private suspend fun revokeChatGPT(clientId: String, refreshToken: String): Boolean {
        repeat(REVOKE_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(attempt.seconds)
            try {
                oauthClient.revokeToken(ChatGPTAuth.revokeRequest(clientId, refreshToken))
                return true
            } catch (_: IOException) {
                // 重试，仍失败由界面提示用户
            }
        }
        return false
    }

    /**
     * 需要刷新时在 [appScope] 里执行，调用方被取消（停止生成、关掉额度界面）时打断不了已经发出的刷新：
     * 服务端一收到请求就会轮换 refresh token，新的没存下来就只能重新登录。
     */
    override suspend fun getCredential(
        setting: ProviderSetting.Account,
        rejectedAccessToken: String?,
    ): OAuthCredential {
        // 绝大多数请求的 token 都还有效，直接返回，不用切线程排队拿锁
        findAccount(setting.id)?.credential
            ?.takeUnless { it.needsRefresh(rejectedAccessToken) }
            ?.let { return it }
        return appScope.async(Dispatchers.IO) {
            refreshIfNeeded(setting, rejectedAccessToken)
        }.await()
    }

    /**
     * 按提供商串行刷新。拿到锁后重新读设置：并发请求可能已经刷新过，refresh token 只能用一次。
     */
    private suspend fun refreshIfNeeded(
        setting: ProviderSetting.Account,
        rejectedAccessToken: String?,
    ): OAuthCredential {
        return refreshLock(setting.id).withLock {
            val latest = findAccount(setting.id) ?: setting
            val credential = latest.credential ?: error("${latest.name}: not signed in")
            if (!credential.needsRefresh(rejectedAccessToken)) return@withLock credential

            val refreshToken = credential.refreshToken
                ?: error("${latest.name}: session expired, please sign in again")
            val refreshed = try {
                when (latest) {
                    is ProviderSetting.ChatGPT -> {
                        val registration = latest.registration ?: error("${latest.name}: not signed in")
                        ChatGPTAuth.toCredential(
                            token = oauthClient.refreshToken(
                                ChatGPTAuth.refreshRequest(registration.clientId, refreshToken)
                            ),
                            registration = registration,
                            previousRefreshToken = refreshToken,
                        )
                    }

                    is ProviderSetting.Grok -> GrokAuth.toCredential(
                        token = oauthClient.refreshToken(GrokAuth.refreshRequest(refreshToken)),
                        previous = credential,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw IllegalStateException(
                    "${latest.name}: failed to refresh sign-in, please sign in again",
                    e
                )
            }
            // 刷新期间用户可能退出或换了账号，这时结果作废，不能把旧会话写回去
            if (!replaceCredential(latest.id, expected = credential, credential = refreshed)) {
                refreshed.refreshToken?.let { discardedRefreshTokens[latest.id] = it }
                error("${latest.name}: sign-in changed during refresh, please try again")
            }
            refreshed
        }
    }

    private suspend fun loginChatGPT(registration: ChatGPTRegistration?, context: Context): ChatGPTLogin =
        withContext(Dispatchers.IO) {
            val hostId = ChatGPTAuth.loadHostId(File(context.noBackupFilesDir, "chatgpt_agent_host_id"))
            val pkce = oauthClient.generatePkce()
            val state = oauthClient.generateState()
            val nonce = oauthClient.generateState()
            val session = chatGPTCallbackServer.openSession(context, state)
            try {
                val authorizationUrl = oauthClient.buildAuthorizationUrl(
                    ChatGPTAuth.authorizationRequest(
                        registration = registration,
                        hostId = hostId,
                        pkce = pkce,
                        state = state,
                        nonce = nonce,
                        redirectUri = session.redirectUri,
                    )
                )
                withContext(Dispatchers.Main) {
                    CustomTabsOAuthAuthorizationLauncher.launch(context, authorizationUrl)
                }
                val callback =
                    session.awaitCallback(AUTHORIZATION_TIMEOUT) ?: error("Authorization timed out")
                completeChatGPTLogin(callback, registration, pkce.verifier, nonce, session.redirectUri)
            } finally {
                withContext(NonCancellable) { session.close() }
            }
        }

    /** 用授权回调换 token 并校验身份。[registration] 是重新登录的账号，首次登录时为 null。 */
    internal suspend fun completeChatGPTLogin(
        callback: OAuthCallback,
        registration: ChatGPTRegistration?,
        codeVerifier: String,
        nonce: String,
        redirectUri: String,
    ): ChatGPTLogin {
        callback.error?.let { code ->
            error(listOfNotNull(code, callback.errorDescription).joinToString(": "))
        }
        val code = callback.code ?: error("No authorization code returned")
        val issuedClientId = callback.clientId?.takeIf { it.isNotBlank() }
        val clientId = if (registration == null) {
            val newClientId = issuedClientId?.takeIf { it != ChatGPTAuth.DYNAMIC_CLIENT_ID }
                ?: error("No client ID was issued")
            // 这时 OpenAI 那边已经注册好了，后面的步骤失败时要能沿用，不然每重试一次就多一个 RikkaHub
            settingsStore.update { it.withChatGPTRegistration(ChatGPTRegistration(newClientId)) }
            newClientId
        } else {
            // 重新登录时回调可以不带 client_id，带了就必须是原来的
            check(issuedClientId == null || issuedClientId == registration.clientId) { "Unexpected client ID" }
            registration.clientId
        }

        val token = oauthClient.exchangeAuthorizationCode(
            ChatGPTAuth.codeRequest(clientId, code, codeVerifier, redirectUri)
        )
        val claims = ChatGPTAuth.verifyIdToken(
            idToken = token.idToken ?: error("No ID token returned"),
            jwks = fetchChatGPTJwks(),
            clientId = clientId,
            nonce = nonce,
        )
        val subject = claims.claimString("sub") ?: error("ID token has no subject")
        check(registration?.subject == null || registration.subject == subject) {
            "Signed in with a different ChatGPT account"
        }

        val granted = ChatGPTAuth.isPlanUsageGranted(token)
        val newRegistration = ChatGPTRegistration(
            clientId = clientId,
            subject = subject,
            email = claims.claimString("email") ?: registration?.email,
            planUsageGranted = granted,
        )
        if (!granted) {
            // 没有套餐额度的权限就发不了请求，这个会话没有用处
            token.refreshToken?.let { revokeChatGPT(clientId, it) }
            return ChatGPTLogin(credential = null, registration = newRegistration)
        }
        return ChatGPTLogin(ChatGPTAuth.toCredential(token, newRegistration), newRegistration)
    }

    private suspend fun fetchChatGPTJwks(): JsonObject {
        val request = Request.Builder().url(ChatGPTAuth.JWKS_URL).header("Accept", "application/json").build()
        return client.newCall(request).await().use { response ->
            check(response.isSuccessful) { "Failed to fetch signing keys: HTTP ${response.code}" }
            JsonInstant.parseToJsonElement(response.body.string()).jsonObject
        }
    }

    // 登录由 appScope（主线程）发起，网络请求和读响应体都放到 IO
    private suspend fun loginGrok(providerId: Uuid, context: Context): OAuthCredential =
        withContext(Dispatchers.IO) {
            val authorization =
                oauthClient.requestDeviceAuthorization(GrokAuth.deviceAuthorizationRequest())
            // 带 user_code 的地址打开后不用手动输入
            val url = authorization.verificationUriComplete ?: authorization.verificationUri
            require(url.startsWith("https://")) { "Invalid verification URL: $url" }
            setStatus(providerId, AccountLoginStatus.DeviceCode(authorization.userCode, url))
            withContext(Dispatchers.Main) {
                CustomTabsOAuthAuthorizationLauncher.launch(context, url)
            }
            val token = oauthClient.awaitDeviceToken(
                GrokAuth.deviceTokenRequest(authorization.deviceCode),
                authorization
            )
            val credential = GrokAuth.toCredential(token, previous = null)
            if (credential.email != null) credential else credential.copy(email = fetchGrokEmail(credential))
        }

    // token 里没有邮箱时查 userinfo，只用于界面展示，查不到不影响登录
    private suspend fun fetchGrokEmail(credential: OAuthCredential): String? = runCatching {
        val request = Request.Builder()
            .url(GrokAuth.USERINFO_ENDPOINT)
            .header("Authorization", "Bearer ${credential.accessToken}")
            .header("Accept", "application/json")
            .build()
        client.newCall(request).await().use { response ->
            if (!response.isSuccessful) return@use null
            JsonInstant.parseToJsonElement(response.body.string()).jsonObject.claimString("email")
        }
    }.onFailure { Log.w(TAG, "Failed to fetch Grok userinfo", it) }.getOrNull()

    private suspend fun updateAccount(
        providerId: Uuid,
        transform: (ProviderSetting.Account) -> ProviderSetting.Account,
    ) {
        settingsStore.update { old ->
            old.copy(
                providers = old.providers.map { provider ->
                    if (provider.id == providerId && provider is ProviderSetting.Account) {
                        transform(provider)
                    } else {
                        provider
                    }
                }
            )
        }
    }

    /** 设置里的凭据仍是 [expected] 时才替换，返回是否替换了 */
    private suspend fun replaceCredential(
        providerId: Uuid,
        expected: OAuthCredential,
        credential: OAuthCredential,
    ): Boolean {
        var replaced = false
        settingsStore.update { old ->
            old.copy(
                providers = old.providers.map { provider ->
                    if (provider.id == providerId && provider is ProviderSetting.Account &&
                        provider.credential == expected) {
                        replaced = true
                        provider.withCredential(credential)
                    } else {
                        provider
                    }
                }
            )
        }
        return replaced
    }

    // 刚被服务端拒绝，或者快过期了
    private fun OAuthCredential.needsRefresh(rejectedAccessToken: String?): Boolean =
        accessToken == rejectedAccessToken ||
            (expiresAt > 0 && System.currentTimeMillis() >= expiresAt - TOKEN_REFRESH_LEEWAY_MS)

    private fun findAccount(providerId: Uuid): ProviderSetting.Account? =
        settingsStore.settingsFlow.value.providers
            .find { it.id == providerId } as? ProviderSetting.Account

    private fun setStatus(providerId: Uuid, status: AccountLoginStatus?) {
        _loginStatus.update { if (status == null) it - providerId else it + (providerId to status) }
    }
}

/**
 * 界面整份写回提供商时用：凭据只能由 [ProviderAccountManager] 修改，
 * 编辑期间后台可能已经刷新过 token，旧凭据写回会把轮换后的 refresh token 覆盖掉。
 */
fun ProviderSetting.preserveCredential(latest: ProviderSetting): ProviderSetting = when {
    this is ProviderSetting.ChatGPT && latest is ProviderSetting.ChatGPT ->
        copy(credential = latest.credential, registration = latest.registration)

    this is ProviderSetting.Account && latest is ProviderSetting.Account -> withCredential(latest.credential)
    else -> this
}

/** ChatGPT 登录的结果，[credential] 为 null 表示用户没有允许使用套餐额度 */
internal class ChatGPTLogin(val credential: OAuthCredential?, val registration: ChatGPTRegistration)
