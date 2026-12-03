package dev.snapswitch.ha

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * Signs in to Home Assistant with a username and password, the way its own login page does
 * (the `login_flow` API, then an OAuth2 authorization-code exchange), so nobody has to type a
 * long-lived token on a watch keyboard.
 *
 * The client id is the server's own address: Home Assistant accepts any redirect URI on the
 * same host as the client id without fetching anything, and this way the app doesn't pose as
 * any other client.
 */
class HaAuth(private val http: OkHttpClient) {

    data class Tokens(val access: String, val expiresAtMs: Long, val refresh: String?)

    /** A step of the login flow that needs input: the password form, or a one-time code (MFA). */
    data class Step(val flowId: String, val fields: List<String>, val error: String?) {
        val isMfa: Boolean get() = "code" in fields
    }

    sealed interface Result {
        data class NeedsInput(val step: Step) : Result
        data class SignedIn(val tokens: Tokens) : Result
    }

    /** Starts a login flow on [baseUrl]; the first step asks for username and password. */
    suspend fun begin(baseUrl: String): Step {
        val base = HaSocket.normalizeBaseUrl(baseUrl)
        val body = buildJsonObject {
            put("client_id", clientId(base))
            put("handler", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("homeassistant")); add(kotlinx.serialization.json.JsonNull) })
            put("redirect_uri", redirectUri(base))
        }
        val reply = postJson("$base/auth/login_flow", body.toString().toRequestBody(JsonType))
        return stepOf(reply) ?: throw IOException(reply.string("reason") ?: "Home Assistant didn't offer a sign-in form")
    }

    /** Answers [step] with [values] (field name → value). */
    suspend fun submit(baseUrl: String, step: Step, values: Map<String, String>): Result {
        val base = HaSocket.normalizeBaseUrl(baseUrl)
        val body = buildJsonObject {
            put("client_id", clientId(base))
            values.forEach { (k, v) -> put(k, v) }
        }
        val reply = postJson("$base/auth/login_flow/${step.flowId}", body.toString().toRequestBody(JsonType))
        return when (reply.string("type")) {
            "create_entry" -> {
                val code = reply.string("result") ?: throw IOException("Sign-in finished without a code")
                Result.SignedIn(exchange(base, FormBody.Builder()
                    .add("grant_type", "authorization_code")
                    .add("code", code)
                    .add("client_id", clientId(base))
                    .build()))
            }
            "form" -> Result.NeedsInput(stepOf(reply)!!)
            "abort" -> throw IOException(abortMessage(reply.string("reason")))
            else -> throw IOException("Unexpected reply from Home Assistant")
        }
    }

    /** A fresh access token from a stored refresh token. */
    suspend fun refresh(baseUrl: String, refreshToken: String): Tokens {
        val base = HaSocket.normalizeBaseUrl(baseUrl)
        return exchange(base, FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken)
            .add("client_id", clientId(base))
            .build()).copy(refresh = refreshToken)
    }

    /** Revokes the refresh token on sign-out, so the session disappears from the user's profile. */
    suspend fun revoke(baseUrl: String, refreshToken: String) {
        val base = HaSocket.normalizeBaseUrl(baseUrl)
        runCatching {
            post("$base/auth/revoke", FormBody.Builder().add("token", refreshToken).build())
        }
    }

    private suspend fun exchange(base: String, form: FormBody): Tokens {
        val reply = post("$base/auth/token", form)
        val access = reply.string("access_token") ?: throw AuthFailedException(
            reply.string("error_description") ?: "Home Assistant refused the sign-in",
        )
        val expiresIn = (reply.int("expires_in") ?: 1800).toLong()
        return Tokens(access, System.currentTimeMillis() + expiresIn * 1000, reply.string("refresh_token"))
    }

    private fun stepOf(reply: JsonObject): Step? {
        if (reply.string("type") != "form") return null
        val flowId = reply.string("flow_id") ?: return null
        val fields = reply["data_schema"]?.arrOrEmpty
            ?.mapNotNull { (it as? JsonObject)?.string("name") } ?: emptyList()
        val error = (reply["errors"] as? JsonObject)?.string("base")
        return Step(flowId, fields, error?.let(::errorMessage))
    }

    private suspend fun postJson(url: String, body: RequestBody): JsonObject = post(url, body)

    private suspend fun post(url: String, body: RequestBody): JsonObject = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).post(body).build()
        http.newCall(request).execute().use { response ->
            val text = response.body.string()
            val json = runCatching { HaSocket.HaJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
            when {
                json != null && (response.isSuccessful || json.containsKey("error") || json.containsKey("type")) -> json
                response.code == 400 && "client id" in text.lowercase() ->
                    throw IOException("Home Assistant didn't accept this address for signing in")
                response.code == 403 -> throw IOException("Home Assistant blocked this sign-in (too many attempts?)")
                response.code == 404 -> throw IOException("No Home Assistant at that address")
                else -> throw IOException("Home Assistant answered ${response.code}")
            }
        }
    }

    companion object {
        private val JsonType = "application/json".toMediaType()

        fun clientId(base: String) = "$base/"
        fun redirectUri(base: String) = "$base/?auth_callback=1"

        fun errorMessage(code: String): String = when (code) {
            "invalid_auth" -> "Wrong username or password"
            "invalid_code" -> "Wrong code"
            "invalid_login" -> "Can't sign in from here"
            else -> code.replace('_', ' ').replaceFirstChar { it.uppercase() }
        }

        private fun abortMessage(reason: String?): String = when (reason) {
            "login_expired" -> "The sign-in took too long. Try again."
            "no_more_retries" -> "Too many wrong codes. Try again."
            else -> reason?.replace('_', ' ') ?: "Sign-in was cancelled"
        }
    }
}
