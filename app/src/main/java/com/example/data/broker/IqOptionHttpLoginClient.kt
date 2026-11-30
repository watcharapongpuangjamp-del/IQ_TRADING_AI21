package com.example.data.broker

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Performs only the HTTPS credential exchange documented by iqair 1.0.0.
 *
 * It does not claim that authentication is complete: the returned SSID must still
 * be presented to the WebSocket and the resulting profile must be verified as
 * PRACTICE before the application exposes a connected account.
 *
 * TLS verification is deliberately left at OkHttp's secure defaults.
 */
class IqOptionHttpLoginClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
) {
    sealed interface Result {
        data class Authenticated internal constructor(
            internal val ssid: String
        ) : Result

        data class Rejected(
            val httpStatus: Int,
            val reasonCode: String
        ) : Result

        data object ChallengeOrUnsupportedFlow : Result
    }

    /**
     * Password is supplied as a mutable char array so the caller can wipe it.
     * OkHttp FormBody requires String values, so a short-lived String is created
     * for request encoding; it is never retained by this class or written to logs.
     */
    suspend fun login(email: String, password: CharArray): Result = withContext(Dispatchers.IO) {
        require(email.isNotBlank()) { "Email is required." }
        require(password.isNotEmpty()) { "Password is required." }

        val passwordValue = password.concatToString()
        try {
            val requestBody = FormBody.Builder()
                .add("identifier", email.trim())
                .add("password", passwordValue)
                .build()

            val request = Request.Builder()
                .url(LOGIN_URL)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json, text/plain, */*")
                .post(requestBody)
                .build()

            val response = client.newCall(request).execute()
            response.use { http ->
                val authUrl = HttpUrl.get(LOGIN_URL)
                val ssid = extractSecureSsid(
                    setCookieHeaders = http.headers("Set-Cookie"),
                    authUrl = authUrl,
                    websocketUrl = HttpUrl.get(WEBSOCKET_ORIGIN)
                )

                if (http.isSuccessful && ssid != null) {
                    Result.Authenticated(ssid)
                } else if (http.code == 401 || http.code == 403) {
                    Result.Rejected(http.code, "AUTHENTICATION_REJECTED")
                } else if (http.isSuccessful) {
                    // The package source only proves the SSID-cookie flow. Do not
                    // guess at undocumented MFA/challenge response schemas.
                    Result.ChallengeOrUnsupportedFlow
                } else {
                    Result.Rejected(http.code, "HTTP_LOGIN_FAILED")
                }
            }
        } catch (error: IOException) {
            // Do not surface raw exception text: it can contain request details.
            Result.Rejected(0, "NETWORK_ERROR")
        } finally {
            // The mutable caller-owned password array is wiped by PracticeAccountController.
        }
    }

    companion object {
        const val LOGIN_URL = "https://auth.iqoption.com/api/v2/login"
        const val WEBSOCKET_ORIGIN = "https://iqoption.com/"
        const val USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/66.0.3359.139 Safari/537.36"

        internal fun extractSecureSsid(
            setCookieHeaders: List<String>,
            authUrl: HttpUrl = HttpUrl.get(LOGIN_URL),
            websocketUrl: HttpUrl = HttpUrl.get(WEBSOCKET_ORIGIN)
        ): String? = setCookieHeaders.asSequence()
            .mapNotNull { Cookie.parse(authUrl, it) }
            .firstOrNull { cookie ->
                cookie.name == "ssid" &&
                    cookie.value.isNotBlank() &&
                    cookie.secure &&
                    cookie.matches(websocketUrl)
            }
            ?.value
    }
}
