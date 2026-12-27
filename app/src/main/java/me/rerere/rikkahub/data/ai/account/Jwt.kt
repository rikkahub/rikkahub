package me.rerere.rikkahub.data.ai.account

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import me.rerere.common.http.stringOrNull
import me.rerere.oauth.OAuthHttpClient
import me.rerere.rikkahub.utils.JsonInstant
import java.math.BigInteger
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

/** 只解码 JWT 的 payload，不校验签名，需要校验时用 [verifyJwtSignature] */
internal fun decodeJwtPayload(jwt: String): JsonObject? {
    val parts = jwt.split('.')
    if (parts.size != 3) return null
    return runCatching {
        val payload = Base64.getUrlDecoder().decode(parts[1]).decodeToString()
        JsonInstant.parseToJsonElement(payload).jsonObject
    }.getOrNull()
}

/** 用 [jwks] 里的公钥校验 RS256 签名，格式不对、找不到公钥或签名不符都返回 false */
internal fun verifyJwtSignature(jwt: String, jwks: JsonObject): Boolean = runCatching {
    val (header, payload, signature) = jwt.split('.').also { require(it.size == 3) }
    val decoder = Base64.getUrlDecoder()
    val headerJson = JsonInstant.parseToJsonElement(decoder.decode(header).decodeToString()).jsonObject
    // 算法写死，不能由 token 自己决定
    require(headerJson.claimString("alg") == "RS256")
    val keyId = requireNotNull(headerJson.claimString("kid"))
    val key = jwks.getValue("keys").jsonArray.map { it.jsonObject }
        .first { it.claimString("kid") == keyId && it.claimString("kty") == "RSA" }
    fun number(name: String) = BigInteger(1, decoder.decode(key.claimString(name)))
    val publicKey = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(number("n"), number("e")))
    Signature.getInstance("SHA256withRSA").run {
        initVerify(publicKey)
        update("$header.$payload".toByteArray(Charsets.US_ASCII))
        verify(decoder.decode(signature))
    }
}.getOrDefault(false)

internal fun JsonObject.claimString(key: String): String? = stringOrNull(key)?.takeIf { it.isNotBlank() }

internal fun JsonObject.claimLong(key: String): Long? = (get(key) as? JsonPrimitive)?.longOrNull

/** access token 的过期时间（毫秒时间戳）：优先用响应的 expires_in，其次是 JWT 的 exp，都没有时为 0（未知） */
internal fun OAuthHttpClient.TokenResponse.expiresAtMillis(accessClaims: JsonObject?, now: Long): Long =
    expiresIn?.takeIf { it > 0 }?.let { now + it * 1000 }
        ?: accessClaims?.claimLong("exp")?.let { it * 1000 }
        ?: 0L
