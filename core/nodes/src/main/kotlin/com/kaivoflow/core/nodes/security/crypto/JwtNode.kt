package com.kaivoflow.core.nodes.security.crypto

import com.kaivoflow.core.engine.StepContext
import com.kaivoflow.core.engine.StepExecutionException
import com.kaivoflow.core.engine.StepExecutor
import com.kaivoflow.core.engine.StepResult
import com.kaivoflow.core.engine.Values
import com.kaivoflow.core.model.FlowData
import com.kaivoflow.core.model.NodeSpec
import com.kaivoflow.core.model.ParamJson
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamType
import com.kaivoflow.core.model.StepCategory
import com.kaivoflow.core.nodes.selectOptions
import kotlinx.collections.immutable.persistentListOf
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * n8n's JWT node with HMAC (HS256, HS384, HS512): sign a payload into a token, decode a token, or verify its signature and
 * expiry. The secret never appears in output or logs.
 */
class JwtNode : StepExecutor {
    override val spec = NodeSpec(
        id = "security.jwt",
        title = "JWT",
        category = StepCategory.Transform,
        subtitle = "Sign, decode or verify JSON Web Tokens",
        iconKey = "key",
        params = persistentListOf(
            ParamSpec("operation", "Operation", ParamType.Select, default = "sign",
                options = selectOptions("sign" to "Sign a token", "decode" to "Decode (no check)", "verify" to "Verify and decode")),
            ParamSpec("payload", "Payload (JSON)", ParamType.Json, default = "{\"sub\": \"{{ \$json.id }}\"}", showWhen = mapOf("operation" to listOf("sign"))),
            ParamSpec("token", "Token", ParamType.Text, showWhen = mapOf("operation" to listOf("decode", "verify"))),
            ParamSpec("secret", "Secret", ParamType.Secret, showWhen = mapOf("operation" to listOf("sign", "verify"))),
            ParamSpec("algorithm", "Algorithm", ParamType.Select, default = "HS256", options = selectOptions("HS256" to "HS256", "HS384" to "HS384", "HS512" to "HS512"),
                showWhen = mapOf("operation" to listOf("sign", "verify"))),
            ParamSpec("expiresIn", "Expires in (seconds)", ParamType.Number, default = 3600, showWhen = mapOf("operation" to listOf("sign")),
                hint = "0 for a token that never expires"),
            ParamSpec("outputField", "Save as", ParamType.Text, default = "jwt"),
        ),
        keywords = persistentListOf("jwt", "json web token", "token", "sign", "verify", "bearer", "auth"),
    )

    override suspend fun execute(ctx: StepContext): StepResult {
        val out = ctx.input.ifEmpty { listOf(FlowData()) }.mapIndexed { i, item ->
            val p = ctx.paramsFor(i)
            val field = Values.asString(p["outputField"], "jwt").ifBlank { "jwt" }
            val result: Any? = when (Values.asString(p["operation"], "sign")) {
                "decode" -> decode(ctx, Values.asString(p["token"]))
                "verify" -> verify(ctx, Values.asString(p["token"]), secret(ctx, p), Values.asString(p["algorithm"], "HS256"))
                else -> sign(ctx, p)
            }
            item.copy(json = item.json + (field to result))
        }
        return ctx.output(out)
    }

    private fun secret(ctx: StepContext, p: Map<String, Any?>): String =
        Values.asString(p["secret"]).ifBlank { throw StepExecutionException(ctx.step.id, ctx.step.name, "add the secret") }

    private fun sign(ctx: StepContext, p: Map<String, Any?>): String {
        val alg = Values.asString(p["algorithm"], "HS256")
        val payload = when (val raw = p["payload"]) {
            is Map<*, *> -> Values.asMap(raw)
            is String -> (ParamJson.parse(raw) as? ParamJson.Parsed.Ok)?.value?.let { Values.asMap(it) }
                ?: throw StepExecutionException(ctx.step.id, ctx.step.name, "the payload is not valid JSON")
            else -> emptyMap()
        }.toMutableMap()
        val now = System.currentTimeMillis() / 1000
        payload.putIfAbsent("iat", now)
        val ttl = (Values.asDouble(p["expiresIn"]) ?: 3600.0).toLong()
        if (ttl > 0) payload.putIfAbsent("exp", now + ttl)
        val header = b64(ParamJson.write(mapOf("alg" to alg, "typ" to "JWT")).toByteArray())
        val body = b64(ParamJson.write(payload).toByteArray())
        return "$header.$body.${b64(hmac(alg, secret(ctx, p), "$header.$body"))}"
    }

    private fun decode(ctx: StepContext, token: String): Map<String, Any?> {
        val parts = token.trim().removePrefix("Bearer ").trim().split('.')
        if (parts.size != 3) throw StepExecutionException(ctx.step.id, ctx.step.name, "this is not a JWT (it needs three parts)")
        fun part(s: String) = runCatching { String(Base64.getUrlDecoder().decode(s)) }.getOrNull()
            ?.let { (ParamJson.parse(it) as? ParamJson.Parsed.Ok)?.value?.let(Values::asMap) }
            ?: throw StepExecutionException(ctx.step.id, ctx.step.name, "the token could not be read")
        return mapOf("header" to part(parts[0]), "payload" to part(parts[1]))
    }

    private fun verify(ctx: StepContext, token: String, secret: String, alg: String): Map<String, Any?> {
        val clean = token.trim().removePrefix("Bearer ").trim()
        val decoded = decode(ctx, clean)
        val parts = clean.split('.')
        val expected = b64(hmac(alg, secret, "${parts[0]}.${parts[1]}"))
        val signatureOk = java.security.MessageDigest.isEqual(expected.toByteArray(), parts[2].toByteArray())
        val exp = (Values.asMap(decoded["payload"])["exp"] as? Number)?.toLong()
        val expired = exp != null && exp < System.currentTimeMillis() / 1000
        return decoded + mapOf("valid" to (signatureOk && !expired), "signatureValid" to signatureOk, "expired" to expired)
    }

    private fun hmac(alg: String, secret: String, data: String): ByteArray {
        val name = when (alg) { "HS384" -> "HmacSHA384"; "HS512" -> "HmacSHA512"; else -> "HmacSHA256" }
        return Mac.getInstance(name).apply { init(SecretKeySpec(secret.toByteArray(), name)) }.doFinal(data.toByteArray())
    }

    private fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
