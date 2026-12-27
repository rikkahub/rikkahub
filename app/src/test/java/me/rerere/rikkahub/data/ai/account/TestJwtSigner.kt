package me.rerere.rikkahub.data.ai.account

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import me.rerere.rikkahub.utils.JsonInstant
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64

/** 用临时生成的 RSA 密钥签发 JWT，[jwks] 是对应的公钥 */
internal class TestJwtSigner {
    private val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    val jwks: JsonObject = (keyPair.public as RSAPublicKey).let { key ->
        JsonInstant.parseToJsonElement(
            """{"keys":[{"kty":"RSA","kid":"key-1","n":"${key.modulus.encode()}","e":"${key.publicExponent.encode()}"}]}"""
        ).jsonObject
    }

    fun sign(payload: String, alg: String = "RS256"): String {
        val content = listOf("""{"alg":"$alg","kid":"key-1"}""", payload)
            .joinToString(".") { encode(it.toByteArray()) }
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(keyPair.private)
            update(content.toByteArray())
            sign()
        }
        return "$content.${encode(signature)}"
    }

    private fun BigInteger.encode() = encode(toByteArray().dropWhile { it == 0.toByte() }.toByteArray())

    private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
