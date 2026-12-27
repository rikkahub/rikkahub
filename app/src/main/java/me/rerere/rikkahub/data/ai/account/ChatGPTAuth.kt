package me.rerere.rikkahub.data.ai.account

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import me.rerere.ai.provider.ChatGPTRegistration
import me.rerere.ai.provider.OAuthCredential
import me.rerere.oauth.OAuthHttpClient
import java.io.File
import kotlin.uuid.Uuid

/**
 * Sign in with ChatGPT 的协议参数，参照 https://developers.openai.com/siwc/token-sharing-open-source
 *
 * 首次登录用 [DYNAMIC_CLIENT_ID] 发起，用户同意后由回调带回签发给该账号的 client_id，
 * 换 token、刷新、撤销和以后重新登录都用签发的这个。
 */
internal object ChatGPTAuth {
    private const val ISSUER = "https://auth.openai.com"
    private const val AUTHORIZATION_ENDPOINT = "$ISSUER/api/accounts/authorize"
    private const val TOKEN_ENDPOINT = "$ISSUER/api/accounts/oauth/token"
    private const val REVOCATION_ENDPOINT = "$ISSUER/api/accounts/oauth/revoke"
    const val JWKS_URL = "$ISSUER/.well-known/jwks.json"

    const val DYNAMIC_CLIENT_ID = "dynamic_agent_client"
    private const val AGENT_NAME = "RikkaHub"
    private const val RESOURCE = "https://api.openai.com/v1"
    private const val PLAN_USAGE_SCOPE = "chatgpt.tokens.use.direct"
    private const val SCOPE = "openid profile email offline_access resource.invoke $PLAN_USAGE_SCOPE"

    // 重新登录时只允许换端口，主机和路径必须和注册时一致，不能改
    const val CALLBACK_PORT = 1455
    const val CALLBACK_PATH = "/auth/callback"
    const val CALLBACK_HOST = "127.0.0.1"

    // 设备时钟可能不准
    private const val CLOCK_SKEW_SECONDS = 300L

    /** [registration] 为 null 时注册新的客户端，否则重新登录已经注册过的账号 */
    fun authorizationRequest(
        registration: ChatGPTRegistration?,
        hostId: String,
        pkce: OAuthHttpClient.Pkce,
        state: String,
        nonce: String,
        redirectUri: String,
    ) = OAuthHttpClient.AuthorizationRequest(
        authorizationEndpoint = AUTHORIZATION_ENDPOINT,
        clientId = registration?.clientId ?: DYNAMIC_CLIENT_ID,
        redirectUri = redirectUri,
        pkce = pkce,
        state = state,
        scope = SCOPE,
        resources = listOf(RESOURCE),
        additionalParameters = buildMap {
            put("nonce", nonce)
            put("ext_agent_host_id", hostId)
            if (registration == null) {
                put("agent_name_hint", AGENT_NAME)
            } else {
                registration.email?.let { put("login_hint", it) }
                // 上次没同意使用套餐额度，不要求重新同意的话会直接沿用上次的结果
                if (!registration.planUsageGranted) put("prompt", "consent")
            }
        },
    )

    fun codeRequest(clientId: String, code: String, codeVerifier: String, redirectUri: String) =
        OAuthHttpClient.AuthorizationCodeTokenRequest(
            tokenEndpoint = TOKEN_ENDPOINT,
            clientId = clientId,
            code = code,
            codeVerifier = codeVerifier,
            redirectUri = redirectUri,
            resources = listOf(RESOURCE),
        )

    fun refreshRequest(clientId: String, refreshToken: String) = OAuthHttpClient.RefreshTokenRequest(
        tokenEndpoint = TOKEN_ENDPOINT,
        clientId = clientId,
        refreshToken = refreshToken,
        resources = listOf(RESOURCE),
    )

    fun revokeRequest(clientId: String, refreshToken: String) = OAuthHttpClient.RevokeTokenRequest(
        revocationEndpoint = REVOCATION_ENDPOINT,
        clientId = clientId,
        token = refreshToken,
        tokenTypeHint = "refresh_token",
    )

    /** 用户可以只同意登录、不同意使用套餐额度，以实际授予的权限为准 */
    fun isPlanUsageGranted(token: OAuthHttpClient.TokenResponse): Boolean {
        val scope = token.scope ?: decodeJwtPayload(token.accessToken)?.claimString("scope")
        return scope.orEmpty().split(' ').contains(PLAN_USAGE_SCOPE)
    }

    /** 校验 ID token 的签名、签发方、受众、有效期和 [nonce]，返回里面的声明，不通过时抛出异常 */
    fun verifyIdToken(
        idToken: String,
        jwks: JsonObject,
        clientId: String,
        nonce: String,
        now: Long = System.currentTimeMillis(),
    ): JsonObject {
        require(verifyJwtSignature(idToken, jwks)) { "Invalid ID token signature" }
        val claims = requireNotNull(decodeJwtPayload(idToken)) { "Malformed ID token" }
        val audiences = when (val aud = claims["aud"]) {
            is JsonArray -> aud.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonPrimitive -> listOfNotNull(aud.contentOrNull)
            else -> emptyList()
        }
        require(claims.claimString("iss") == ISSUER) { "Unexpected ID token issuer" }
        require(clientId in audiences) { "Unexpected ID token audience" }
        require(claims.claimString("nonce") == nonce) { "Unexpected ID token nonce" }
        val expiresAt = requireNotNull(claims.claimLong("exp")) { "ID token has no expiration" }
        require(now / 1000 < expiresAt + CLOCK_SKEW_SECONDS) { "ID token has expired, check the device clock" }
        return claims
    }

    /** 把令牌响应转成凭据，刷新响应不带新的 refresh_token 时沿用 [previousRefreshToken] */
    fun toCredential(
        token: OAuthHttpClient.TokenResponse,
        registration: ChatGPTRegistration,
        previousRefreshToken: String? = null,
        now: Long = System.currentTimeMillis(),
    ) = OAuthCredential(
        accessToken = token.accessToken,
        refreshToken = token.refreshToken ?: previousRefreshToken,
        expiresAt = token.expiresAtMillis(decodeJwtPayload(token.accessToken), now),
        accountId = registration.subject,
        email = registration.email,
    )

    /**
     * 这台设备的 `ext_agent_host_id`，首次使用时生成并保存在 [file]。
     *
     * 每台设备必须不同，所以不放进会被备份和同步的设置里。
     */
    @Synchronized
    fun loadHostId(file: File): String {
        if (file.exists()) {
            file.readText().trim().takeIf { it.startsWith(HOST_ID_PREFIX) }?.let { return it }
        }
        val hostId = HOST_ID_PREFIX + Uuid.random()
        file.writeText(hostId)
        return hostId
    }

    private const val HOST_ID_PREFIX = "urn:uuid:"
}
