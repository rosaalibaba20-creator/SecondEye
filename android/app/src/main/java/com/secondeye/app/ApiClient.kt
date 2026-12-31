package com.secondeye.app

import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class ApiClient {
    private val client = OkHttpClient.Builder().readTimeout(90, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
    private var baseUrl = BuildConfig.BASE_URL.also { require(it.startsWith("https://") || (BuildConfig.DEBUG && (it.startsWith("http://127.0.0.1:") || it.startsWith("http://10.0.2.2:")))) }
    private var invite = ""
    @Synchronized fun configure(url: String, code: String) {
        val parsed = url.trim().toHttpUrlOrNull() ?: error("Invalid URL")
        require(parsed.username.isEmpty() && parsed.password.isEmpty() && parsed.query == null && parsed.fragment == null)
        require(parsed.encodedPath == "/api/v1/")
        require(parsed.isHttps || (BuildConfig.DEBUG && parsed.host in listOf("127.0.0.1","10.0.2.2") && code.isEmpty()))
        require(code.length <= 256 && code.all { it.code in 33..126 })
        baseUrl = parsed.toString(); invite = code
        token = null; session = null
    }
    private var token: String? = null
    private var session: String? = null
    private fun request(path: String, body: okhttp3.RequestBody? = null, key: String? = null): JSONObject {
        val req = Request.Builder().url(baseUrl + path).apply {
            token?.let { header("Authorization", "Bearer $it") }
            key?.let { header("Idempotency-Key", it) }
            if (path == "auth/guest" && invite.isNotEmpty() && baseUrl.startsWith("https://")) header("X-Alpha-Invite", invite)
            if (body != null) post(body) else get()
        }.build()
        return client.newCall(req).execute().use { response ->
            val content = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw ApiError(response.code)
            JSONObject(content)
        }
    }
    @Synchronized fun analyze(image: ByteArray, key: String): JSONObject {
        val empty = ByteArray(0).toRequestBody(null)
        if (token == null) token = request("auth/guest", empty).getString("access_token")
        if (session == null) session = request("sessions", empty).getString("session_id")
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("session_id", requireNotNull(session))
            .addFormDataPart("locale", "fa-IR").addFormDataPart("intent", "identify")
            .addFormDataPart("image", "device.jpg", image.toRequestBody("image/jpeg".toMediaType())).build()
        try {
            val id = request("analyses", body, key).getString("analysis_id")
            return request("analyses/$id").getJSONObject("result").apply { put("analysis_id", id) }
        } catch (e: ApiError) {
            if (e.code == 401 || e.code == 404) { token = null; session = null }
            throw e
        }
    }
    @Synchronized fun ask(analysisId: String, question: String, requestId: String): JSONObject {
        val body = JSONObject().put("text", question).put("request_id", requestId).toString()
            .toRequestBody("application/json".toMediaType())
        return request("analyses/$analysisId/messages", body)
    }
    @Synchronized fun guide(analysisId: String): JSONObject = request("analyses/$analysisId/guide")
    @Synchronized fun sources(): JSONObject = request("sources")
    class ApiError(val code: Int): RuntimeException("HTTP $code")
}
