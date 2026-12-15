package com.otidotid.alke.ai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import com.otidotid.alke.data.SecurePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Experimental on-device SIWC direct plan usage for a local personal app.
 * https://developers.openai.com/siwc/token-sharing-open-source/sign-in
 * https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference
 * No token is sent to ALKE Cloud Coach; never accepts pasted cookies or API keys.
 */
internal class ChatGptQuotaException : Exception("ChatGPT plan usage is limited. Check Manage usage.")

object ChatGptCoachClient {
    private const val ISSUER = "https://auth.openai.com"
    private const val AUTHORIZE = ISSUER + "/api/accounts/authorize"
    private const val TOKEN = ISSUER + "/api/accounts/oauth/token"
    private const val API = "https://api.openai.com/v1"
    private const val SCOPE = "chatgpt.tokens.use.direct"
    private const val CALLBACK = "/auth/callback"
    private val gate = Mutex()
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS).callTimeout(120, TimeUnit.SECONDS).build()
    private val inferenceHttp = http.newBuilder().readTimeout(180, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS).build()
    private val json = "application/json; charset=utf-8".toMediaType()
    private fun prefs(ctx: Context) = SecurePrefs.of(ctx.applicationContext, "chatgpt_coach_session")
    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    private fun decode(value: String) = Base64.decode(value, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    private fun random() = b64(ByteArray(32).also { SecureRandom().nextBytes(it) })
    private fun sha256(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    private fun record(ctx: Context) = prefs(ctx).getString("session", null)?.let { JSONObject(it) }
    fun connected(ctx: Context): Boolean = record(ctx)?.let {
        it.optString("scope").split(' ').contains(SCOPE) && it.optString("access_token").isNotBlank()
    } == true
    fun selected(ctx: Context): Boolean = prefs(ctx).getBoolean("selected", false)
    fun setSelected(ctx: Context, value: Boolean) {
        require(!value || connected(ctx)) { "Connect ChatGPT first." }
        prefs(ctx).edit().putBoolean("selected", value).apply()
    }
    fun fallback(ctx: Context): Boolean = prefs(ctx).getBoolean("groq_fallback", false)
    fun setFallback(ctx: Context, value: Boolean) { prefs(ctx).edit().putBoolean("groq_fallback", value).apply() }
    fun account(ctx: Context): String = record(ctx)?.optString("email").orEmpty()
    internal fun sessionScope(ctx: Context): String = record(ctx)?.optString("subject").orEmpty()
    suspend fun disconnect(ctx: Context) = gate.withLock {
        prefs(ctx).edit().remove("session").remove("selected").remove("groq_fallback").commit()
        CoachSnapshotMatrix.clear(ctx)
        Unit
    }

    suspend fun signIn(ctx: Context) = gate.withLock {
        withContext(Dispatchers.IO) {
            val previous = record(ctx)
            val p = prefs(ctx)
            val host = p.getString("host", null) ?: ("urn:uuid:" + UUID.randomUUID()).also {
                check(p.edit().putString("host", it).commit())
            }
            val existingClient = previous?.optString("client_id")?.takeIf { it.isNotBlank() }
            val state = random()
            val nonce = random()
            val verifier = random()
            ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 1000
                val redirect = "http://127.0.0.1:" + server.localPort + CALLBACK
                val uri = Uri.parse(AUTHORIZE).buildUpon()
                    .appendQueryParameter("client_id", existingClient ?: "dynamic_agent_client")
                    .appendQueryParameter("ext_agent_host_id", host)
                    .appendQueryParameter("response_type", "code")
                    .appendQueryParameter("redirect_uri", redirect)
                    .appendQueryParameter("scope", "openid profile email offline_access resource.invoke " + SCOPE)
                    .appendQueryParameter("resource", API)
                    .appendQueryParameter("state", state)
                    .appendQueryParameter("nonce", nonce)
                    .appendQueryParameter("code_challenge_method", "S256")
                    .appendQueryParameter("code_challenge", b64(sha256(verifier)))
                    .apply { if (existingClient == null) appendQueryParameter("agent_name_hint", "ALKE Personal") }
                    .build()
                withContext(Dispatchers.Main) {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                val callback = waitForCallback(server, state)
                check(callback.getQueryParameter("error") == null) { "ChatGPT authorization was declined." }
                val code = callback.getQueryParameter("code")?.takeIf { it.isNotBlank() }
                    ?: error("No authorization code received.")
                val returned = callback.getQueryParameter("client_id")
                val clientId = existingClient ?: returned ?: error("No client registration received.")
                check(clientId.startsWith("oaiapp_") && (returned == null || returned == clientId)) {
                    "Unexpected ChatGPT client registration."
                }
                val result = token(FormBody.Builder().add("grant_type", "authorization_code")
                    .add("client_id", clientId).add("code", code).add("code_verifier", verifier)
                    .add("redirect_uri", redirect).add("resource", API).build())
                val identity = validateIdToken(result.getString("id_token"), clientId, nonce)
                val subject = identity.getString("sub")
                check(subject.isNotBlank() && (previous == null || previous.optString("subject") == subject)) {
                    "Different ChatGPT account. Disconnect before changing accounts."
                }
                result.put("client_id", clientId).put("subject", subject)
                    .put("email", if (identity.optBoolean("email_verified")) identity.optString("email") else "")
                save(ctx, result)
            }
        }
    }

    private suspend fun waitForCallback(server: ServerSocket, state: String): Uri {
        val until = android.os.SystemClock.elapsedRealtime() + 600000L
        while (android.os.SystemClock.elapsedRealtime() < until) {
            currentCoroutineContext().ensureActive()
            val socket = try { server.accept() } catch (_: SocketTimeoutException) { continue }
            socket.use {
                it.soTimeout = 1500
                try {
                    // Bounded request line; ignore other local requests and never log callback URLs.
                    val input = it.getInputStream()
                    val line = StringBuilder()
                    while (line.length < 16384) {
                        val byte = input.read()
                        if (byte < 0 || byte == 10) break
                        if (byte != 13) line.append(byte.toChar())
                    }
                    val parts = line.toString().split(' ')
                    val target = parts.getOrNull(1).orEmpty()
                    val callback = Uri.parse(target)
                    val valid = parts.size == 3 && parts[0] == "GET" && callback.isRelative &&
                        callback.path == CALLBACK && callback.getQueryParameters("state") == listOf(state) &&
                        callback.getQueryParameters("code").size <= 1 &&
                        callback.getQueryParameters("client_id").size <= 1 &&
                        callback.getQueryParameters("error").size <= 1 &&
                        (callback.getQueryParameter("code") != null || callback.getQueryParameter("error") != null)
                    val body = if (valid) "Authorization received. Return to ALKE to finish connecting."
                        else "Invalid callback."
                    val response = "HTTP/1.1 " + (if (valid) "200 OK" else "400 Bad Request") +
                        "\r\nContent-Type: text/plain; charset=utf-8\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\nContent-Length: " +
                        body.toByteArray().size + "\r\n\r\n" + body
                    it.getOutputStream().write(response.toByteArray(Charsets.UTF_8))
                    if (valid) return callback
                } catch (_: java.io.IOException) { /* ignore interrupted local browser requests */ }
            }
        }
        error("ChatGPT sign-in expired. Try again.")
    }

    private fun token(form: FormBody): JSONObject {
        val request = Request.Builder().url(TOKEN).post(form).build()
        return http.newCall(request).execute().use {
            check(it.isSuccessful) { "ChatGPT authentication failed (" + it.code + "). Reconnect." }
            JSONObject(it.body?.string().orEmpty())
        }
    }
    private fun validateIdToken(jwt: String, client: String, nonce: String): JSONObject {
        val parts = jwt.split('.')
        check(parts.size == 3) { "Invalid identity token." }
        val header = JSONObject(String(decode(parts[0]), Charsets.UTF_8))
        check(header.optString("alg") == "RS256" && header.optString("kid").isNotBlank()) {
            "Unsupported identity signature."
        }
        val keys = http.newCall(Request.Builder().url(ISSUER + "/.well-known/jwks.json").build())
            .execute().use { response ->
                check(response.isSuccessful) { "Cannot verify ChatGPT identity." }
                JSONObject(response.body?.string().orEmpty()).getJSONArray("keys")
            }
        val key = (0 until keys.length()).map { keys.getJSONObject(it) }
            .singleOrNull { it.optString("kid") == header.getString("kid") && it.optString("kty") == "RSA" }
            ?: error("Unknown identity signing key.")
        val publicKey = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(
            BigInteger(1, decode(key.getString("n"))), BigInteger(1, decode(key.getString("e")))))
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initVerify(publicKey); update((parts[0] + "." + parts[1]).toByteArray(Charsets.US_ASCII))
        }
        check(signature.verify(decode(parts[2]))) { "Invalid identity signature." }
        val claims = JSONObject(String(decode(parts[1]), Charsets.UTF_8))
        val aud = claims.opt("aud")
        val audience = if (aud is JSONArray) (0 until aud.length()).map { aud.getString(it) } else listOf(aud)
        val now = System.currentTimeMillis() / 1000
        check(claims.optString("iss") == ISSUER && audience.contains(client) &&
            (audience.size == 1 || claims.optString("azp") == client) &&
            (!claims.has("azp") || claims.optString("azp") == client) &&
            claims.optLong("exp") > now && claims.optLong("iat") in 1..(now + 60) &&
            (!claims.has("nbf") || claims.optLong("nbf") <= now + 60) &&
            claims.optString("nonce") == nonce) { "ChatGPT identity verification failed." }
        return claims
    }
    private fun save(ctx: Context, result: JSONObject) {
        check(result.optString("scope").split(' ').contains(SCOPE) &&
            result.optString("token_type").equals("Bearer", true) &&
            result.optString("access_token").isNotBlank() && result.optLong("expires_in") > 0) {
            "ChatGPT plan usage was not authorized."
        }
        result.put("expires_at", System.currentTimeMillis() / 1000 + result.getLong("expires_in"))
        check(prefs(ctx).edit().putString("session", result.toString()).commit()) { "Could not save ChatGPT connection." }
    }

    /** No guessing model names, no billed API-key fallback, no partial response marked complete. */
    /** Cancellation closes the active socket, including during streaming. No automatic retry. */
    private suspend fun <T> request(
        request: Request, inference: Boolean = false, read: (Response) -> T,
    ): T = suspendCancellableCoroutine { continuation ->
        val call = (if (inference) inferenceHttp else http).newCall(request)
        if (!inference) call.timeout().timeout(25, TimeUnit.SECONDS)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWith(Result.failure(e))
            }
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching { response.use { read(it) } }
                if (continuation.isActive) continuation.resumeWith(result)
            }
        })
    }

    suspend fun ask(ctx: Context, instructions: String, messages: List<ChatMsg>,
                    consentNow: () -> Boolean, onStage: (String) -> Unit = {}): String = gate.withLock {
        withContext(Dispatchers.IO) {
            onStage("Reading ChatGPT session")
            var session = record(ctx) ?: error("Connect ChatGPT first.")
            check(selected(ctx) && consentNow()) { "Coach data sharing or ChatGPT is disabled." }
            if (session.optLong("expires_at") <= System.currentTimeMillis() / 1000 + 60) {
                val refresh = session.optString("refresh_token").takeIf { it.isNotBlank() }
                    ?: error("ChatGPT session expired. Reconnect.")
                onStage("Refreshing ChatGPT session")
                val form = FormBody.Builder().add("grant_type", "refresh_token")
                    .add("client_id", session.getString("client_id")).add("refresh_token", refresh)
                    .add("resource", API).build()
                val next = request(Request.Builder().url(TOKEN).post(form).build()) {
                    check(it.isSuccessful) { "ChatGPT authentication failed (" + it.code + "). Reconnect." }
                    JSONObject(it.body?.string().orEmpty())
                }
                for (key in listOf("client_id", "subject", "email", "scope", "refresh_token", "id_token")) {
                    if (!next.has(key) && session.has(key)) next.put(key, session.get(key))
                }
                save(ctx, next)
                session = next
            }
            val bearer = "Bearer " + session.getString("access_token")
            onStage("Checking available ChatGPT models")
            val models = request(Request.Builder().url(API + "/models")
                .header("Authorization", bearer).build()) { response ->
                if (response.code == 429) throw ChatGptQuotaException()
                check(response.isSuccessful) { "ChatGPT model discovery failed (" + response.code + ")." }
                JSONObject(response.body?.string().orEmpty()).getJSONArray("models")
            }
            val available = (0 until models.length()).map { models.getJSONObject(it) }
                .filter { it.optString("visibility") == "list" && it.optString("slug").isNotBlank() }
            // Prefer the documented general model when entitled, not a high-latency Pro variant.
            val model = (available.firstOrNull { it.optString("slug") == "gpt-6.2-sol" }
                ?: available.firstOrNull { !it.optString("slug").contains("pro", ignoreCase = true) }
                ?: available.firstOrNull())?.getString("slug") ?: error("No eligible ChatGPT model.")
            val input = JSONArray()
            messages.filter { it.role in setOf("user", "assistant") && it.text.isNotBlank() }.forEach {
                input.put(JSONObject().put("role", it.role).put("content", it.text.take(24000)))
            }
            val payload = JSONObject().put("model", model).put("instructions", instructions)
                .put("input", input).put("store", false).put("stream", true)
            check(selected(ctx) && consentNow()) { "Coach data sharing or ChatGPT is disabled." }
            val inferenceRequest = Request.Builder().url(API + "/responses").header("Authorization", bearer)
                .header("Accept", "text/event-stream").post(payload.toString().toRequestBody(json)).build()
            onStage("Waiting for ChatGPT (" + model + ")")
            val answer = request(inferenceRequest, inference = true) { response ->
                onStage("ChatGPT HTTP " + response.code + " (" + model + ")")
                if (response.code == 429) throw ChatGptQuotaException()
                check(response.isSuccessful) { "ChatGPT request failed (" + response.code + "). Check your plan usage." }
                val source = response.body?.source() ?: error("Empty ChatGPT response.")
                val output = StringBuilder()
                var completed = false
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data.isEmpty() || data == "[DONE]") continue
                    val event = JSONObject(data)
                    when (event.optString("type")) {
                        "response.output_text.delta" -> {
                            if (output.isEmpty()) onStage("Receiving ChatGPT text (" + model + ")")
                            output.append(event.optString("delta"))
                        }
                        "response.completed" -> { completed = true; break }
                        "response.failed", "response.incomplete", "error" -> {
                            val code = event.optJSONObject("response")?.optJSONObject("error")?.optString("code")
                                ?: event.optJSONObject("error")?.optString("code") ?: event.optString("code")
                            if (code in setOf("subscription_sharing_usage_limit_exceeded", "subscription_sharing_usage_unavailable"))
                                throw ChatGptQuotaException()
                            error("ChatGPT did not complete the response. Check your plan usage or reconnect.")
                        }
                    }
                    check(output.length <= 150000) { "ChatGPT response exceeded safe local limit." }
                }
                check(completed && output.isNotBlank()) { "ChatGPT response interrupted or empty." }
                output.toString().trim()
            }
            check(selected(ctx) && consentNow()) { "Coach data sharing or ChatGPT is disabled." }
            answer
        }
    }
}
