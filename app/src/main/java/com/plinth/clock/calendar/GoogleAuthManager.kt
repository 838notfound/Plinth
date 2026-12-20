package com.plinth.clock.calendar

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.Executors

data class GoogleAuthSessionData(
    val oauthClientId: String,
    val oauthClientSecret: String,
    val refreshToken: String,
    val accessToken: String,
    val accessTokenExpiresAtMillis: Long,
    val accountEmail: String
)

/**
 * Pure non-GMS Google OAuth 2.0 PKCE client for Desktop App credentials.
 * Supports both on-device loopback capture (http://127.0.0.1:<port>/callback)
 * and cross-device redirect URL pasting for headless/legacy-browser devices.
 */
class GoogleAuthManager(context: Context) {

    private val appContext = context.applicationContext
    private val store = CryptoTokenStore(appContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val authExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var activeServerSocket: ServerSocket? = null

    fun getOAuthConfig(): GoogleOAuthConfig? {
        val clientId = store.getPlain(KEY_CLIENT_ID).trim()
        val clientSecret = store.getSecret(KEY_CLIENT_SECRET).trim()
        if (clientId.isEmpty() || clientSecret.isEmpty()) return null
        return GoogleOAuthConfig(clientId = clientId, clientSecret = clientSecret)
    }

    fun saveOAuthConfig(config: GoogleOAuthConfig) {
        store.putPlain(KEY_CLIENT_ID, config.clientId.trim())
        store.putSecret(KEY_CLIENT_SECRET, config.clientSecret.trim())
    }

    fun isSignedIn(): Boolean =
        getOAuthConfig() != null && store.getSecret(KEY_REFRESH_TOKEN).isNotBlank()

    fun getConnectedEmail(): String = store.getPlain(KEY_ACCOUNT_EMAIL)

    fun exportSessionData(): GoogleAuthSessionData? {
        val clientId = store.getPlain(KEY_CLIENT_ID).trim()
        val clientSecret = store.getSecret(KEY_CLIENT_SECRET).trim()
        val refreshToken = store.getSecret(KEY_REFRESH_TOKEN).trim()
        val accessToken = store.getSecret(KEY_ACCESS_TOKEN).trim()
        val expiresAt = store.getLong(KEY_EXPIRES_AT_MS, 0L)
        val email = store.getPlain(KEY_ACCOUNT_EMAIL).trim()
        if (clientId.isEmpty() && clientSecret.isEmpty() && refreshToken.isEmpty() && accessToken.isEmpty() && email.isEmpty()) {
            return null
        }
        return GoogleAuthSessionData(
            oauthClientId = clientId,
            oauthClientSecret = clientSecret,
            refreshToken = refreshToken,
            accessToken = accessToken,
            accessTokenExpiresAtMillis = expiresAt,
            accountEmail = email
        )
    }

    fun importSessionData(data: GoogleAuthSessionData, replaceTokens: Boolean = true) {
        cancelLoopbackServer()
        if (data.oauthClientId.isNotBlank() && data.oauthClientSecret.isNotBlank()) {
            store.putPlain(KEY_CLIENT_ID, data.oauthClientId.trim())
            store.putSecret(KEY_CLIENT_SECRET, data.oauthClientSecret.trim())
        }
        if (replaceTokens) {
            if (data.refreshToken.isNotBlank()) {
                store.putSecret(KEY_REFRESH_TOKEN, data.refreshToken.trim())
            } else {
                store.removeKeys(KEY_REFRESH_TOKEN)
            }
            if (data.accessToken.isNotBlank()) {
                store.putSecret(KEY_ACCESS_TOKEN, data.accessToken.trim())
            } else {
                store.removeKeys(KEY_ACCESS_TOKEN)
            }
            if (data.accessTokenExpiresAtMillis > 0L) {
                store.putLong(KEY_EXPIRES_AT_MS, data.accessTokenExpiresAtMillis)
            } else {
                store.removeKeys(KEY_EXPIRES_AT_MS)
            }
            if (data.accountEmail.isNotBlank()) {
                store.putPlain(KEY_ACCOUNT_EMAIL, data.accountEmail.trim())
            } else {
                store.removeKeys(KEY_ACCOUNT_EMAIL)
            }
        }
    }

    fun signOut() {
        cancelLoopbackServer()
        store.removeKeys(
            KEY_ACCESS_TOKEN,
            KEY_REFRESH_TOKEN,
            KEY_EXPIRES_AT_MS,
            KEY_ACCOUNT_EMAIL
        )
    }

    fun buildManualAuthSession(config: GoogleOAuthConfig): PendingAuthSession {
        val redirectUri = "http://127.0.0.1:49152/callback"
        return createAuthSession(config, redirectUri)
    }

    /**
     * Starts an ephemeral loopback HTTP listener on 127.0.0.1 and invokes [onAuthUrlReady]
     * with the OAuth URL to open in a browser. When the browser redirects back to localhost,
     * exchanges the code via PKCE and notifies [onComplete].
     */
    fun startLoopbackAuthFlow(
        onAuthUrlReady: (PendingAuthSession) -> Unit,
        onComplete: (Result<String>) -> Unit
    ) {
        val config = getOAuthConfig()
        if (config == null) {
            onComplete(Result.failure(IllegalStateException("Google Cloud Client ID and Secret are not configured")))
            return
        }

        cancelLoopbackServer()
        authExecutor.execute {
            var server: ServerSocket? = null
            try {
                val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
                server = ServerSocket(0, 1, loopback).apply {
                    soTimeout = 180_000
                }
                activeServerSocket = server

                val port = server.localPort
                val redirectUri = "http://127.0.0.1:$port/callback"
                val session = createAuthSession(config, redirectUri)
                mainHandler.post { onAuthUrlReady(session) }

                val code = awaitLoopbackCallbackCode(server, session.state)
                val email = exchangeCodeAndFetchEmail(config, code, session)
                mainHandler.post { onComplete(Result.success(email)) }
            } catch (_: SocketTimeoutException) {
                mainHandler.post {
                    onComplete(Result.failure(IllegalStateException("Timed out waiting for browser callback")))
                }
            } catch (e: Exception) {
                mainHandler.post { onComplete(Result.failure(e)) }
            } finally {
                try {
                    server?.close()
                } catch (_: Exception) {
                }
                if (activeServerSocket === server) {
                    activeServerSocket = null
                }
            }
        }
    }

    fun completeManualAuthFlow(
        session: PendingAuthSession,
        userInput: String,
        onComplete: (Result<String>) -> Unit
    ) {
        authExecutor.execute {
            val result = completeManualAuthSync(session, userInput)
            mainHandler.post { onComplete(result) }
        }
    }

    fun completeManualAuthSync(
        session: PendingAuthSession,
        userInput: String
    ): Result<String> {
        val config = getOAuthConfig()
            ?: return Result.failure(IllegalStateException("Google Cloud Client ID and Secret are not configured"))
        val extracted = GoogleOAuthParser.extractCodeFromUserInput(userInput, session.state)
        if (extracted.isFailure) {
            return Result.failure(extracted.exceptionOrNull()!!)
        }
        val code = extracted.getOrThrow()
        return try {
            Result.success(exchangeCodeAndFetchEmail(config, code, session))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun cancelLoopbackServer() {
        try {
            activeServerSocket?.close()
        } catch (_: Exception) {
        }
        activeServerSocket = null
    }

    /**
     * Synchronously returns a valid Bearer access token, refreshing via refresh_token if expired.
     * Must only be called off the main thread.
     */
    @Synchronized
    fun getValidAccessTokenSync(forceRefresh: Boolean = false): Result<String> {
        val config = getOAuthConfig()
            ?: return Result.failure(IllegalStateException("OAuth client credentials missing"))
        val refreshToken = store.getSecret(KEY_REFRESH_TOKEN)
        if (refreshToken.isBlank()) {
            return Result.failure(IllegalStateException("Google account not connected"))
        }

        val currentAccess = store.getSecret(KEY_ACCESS_TOKEN)
        val expiresAt = store.getLong(KEY_EXPIRES_AT_MS, 0L)
        if (!forceRefresh && currentAccess.isNotBlank() && System.currentTimeMillis() < expiresAt - 60_000L) {
            return Result.success(currentAccess)
        }

        return refreshAccessTokenSync(config, refreshToken)
    }

    private fun createAuthSession(config: GoogleOAuthConfig, redirectUri: String): PendingAuthSession {
        val rng = SecureRandom()
        val verifierBytes = ByteArray(48)
        rng.nextBytes(verifierBytes)
        val codeVerifier = GoogleOAuthParser.base64UrlNoPadding(verifierBytes)
        val codeChallenge = GoogleOAuthParser.computePkceS256Challenge(codeVerifier)

        val stateBytes = ByteArray(16)
        rng.nextBytes(stateBytes)
        val state = GoogleOAuthParser.base64UrlNoPadding(stateBytes)

        val url = StringBuilder(AUTH_ENDPOINT)
            .append("?client_id=").append(enc(config.clientId))
            .append("&redirect_uri=").append(enc(redirectUri))
            .append("&response_type=code")
            .append("&scope=").append(enc(SCOPES.joinToString(" ")))
            .append("&code_challenge=").append(enc(codeChallenge))
            .append("&code_challenge_method=S256")
            .append("&access_type=offline")
            .append("&prompt=consent")
            .append("&state=").append(enc(state))
            .toString()

        return PendingAuthSession(
            authUrl = url,
            redirectUri = redirectUri,
            codeVerifier = codeVerifier,
            state = state
        )
    }

    private fun awaitLoopbackCallbackCode(server: ServerSocket, expectedState: String): String {
        while (true) {
            val socket = server.accept()
            socket.soTimeout = 5_000
            socket.use { client ->
                val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                val requestLine = reader.readLine().orEmpty()
                // Ignore browser favicon probes while waiting for /callback
                val pathAndQuery = requestLine.split(' ').getOrNull(1).orEmpty()
                if (pathAndQuery.startsWith("/favicon.ico")) {
                    writeHttpResponse(client.getOutputStream(), "404 Not Found", "")
                    return@use
                }

                val query = pathAndQuery.substringAfter('?', "")
                val params = GoogleOAuthParser.parseQueryParams(query)
                val err = params["error"]
                if (!err.isNullOrBlank()) {
                    writeHttpHtml(client.getOutputStream(), "Sign-in cancelled or failed ($err). You may return to Plinth.")
                    throw IllegalStateException("Google OAuth error: $err")
                }

                val code = params["code"]
                val state = params["state"]
                if (code.isNullOrBlank()) {
                    writeHttpHtml(client.getOutputStream(), "Missing authorization code. Please retry from Plinth.")
                    throw IllegalStateException("Missing OAuth code in callback")
                }
                if (state != expectedState) {
                    writeHttpHtml(client.getOutputStream(), "Invalid OAuth state. Please retry from Plinth.")
                    throw IllegalStateException("OAuth state mismatch")
                }

                writeHttpHtml(
                    client.getOutputStream(),
                    "Plinth is now connected to your Google account. You can close this tab and return to Plinth."
                )
                return code
            }
        }
    }

    private fun writeHttpHtml(out: java.io.OutputStream, message: String) {
        val html = """
            <!doctype html>
            <html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>Plinth</title>
            <style>body{background:#212121;color:#fff;font-family:sans-serif;padding:32px;text-align:center;}
            p{color:#B3FFFFFF;max-width:420px;margin:16px auto;line-height:1.5;}</style></head>
            <body><h2>Plinth</h2><p>$message</p></body></html>
        """.trimIndent()
        writeHttpResponse(out, "200 OK", html)
    }

    private fun writeHttpResponse(out: java.io.OutputStream, status: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        out.write(headers.toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun exchangeCodeAndFetchEmail(
        config: GoogleOAuthConfig,
        code: String,
        session: PendingAuthSession
    ): String {
        val form = StringBuilder()
            .append("code=").append(enc(code))
            .append("&client_id=").append(enc(config.clientId))
            .append("&client_secret=").append(enc(config.clientSecret))
            .append("&redirect_uri=").append(enc(session.redirectUri))
            .append("&code_verifier=").append(enc(session.codeVerifier))
            .append("&grant_type=authorization_code")
            .toString()

        val json = postFormForJson(TOKEN_ENDPOINT, form)
        val accessToken = json.optString("access_token", "")
        val refreshToken = json.optString("refresh_token", "")
        val expiresInSec = json.optLong("expires_in", 3600L)
        if (accessToken.isBlank()) {
            throw IllegalStateException("Token exchange returned empty access_token")
        }

        store.putSecret(KEY_ACCESS_TOKEN, accessToken)
        if (refreshToken.isNotBlank()) {
            store.putSecret(KEY_REFRESH_TOKEN, refreshToken)
        }
        store.putLong(KEY_EXPIRES_AT_MS, System.currentTimeMillis() + expiresInSec * 1000L)

        val email = fetchUserEmailSync(accessToken) ?: "Google Account"
        store.putPlain(KEY_ACCOUNT_EMAIL, email)
        return email
    }

    private fun refreshAccessTokenSync(config: GoogleOAuthConfig, refreshToken: String): Result<String> {
        return try {
            val form = StringBuilder()
                .append("client_id=").append(enc(config.clientId))
                .append("&client_secret=").append(enc(config.clientSecret))
                .append("&refresh_token=").append(enc(refreshToken))
                .append("&grant_type=refresh_token")
                .toString()

            val json = postFormForJson(TOKEN_ENDPOINT, form)
            val accessToken = json.optString("access_token", "")
            val expiresInSec = json.optLong("expires_in", 3600L)
            if (accessToken.isBlank()) {
                return Result.failure(IllegalStateException("Refresh returned empty access_token"))
            }
            store.putSecret(KEY_ACCESS_TOKEN, accessToken)
            store.putLong(KEY_EXPIRES_AT_MS, System.currentTimeMillis() + expiresInSec * 1000L)
            Result.success(accessToken)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun fetchUserEmailSync(accessToken: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(USERINFO_ENDPOINT).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Authorization", "Bearer $accessToken")
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            JSONObject(body).optString("email", "").ifBlank { null }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun postFormForJson(endpoint: String, formBody: String): JSONObject {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 15_000
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(formBody) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val errMsg = try {
                    val obj = JSONObject(text)
                    obj.optString("error_description", obj.optString("error", "HTTP $code"))
                } catch (_: Exception) {
                    "HTTP $code"
                }
                throw IllegalStateException("OAuth token error: $errMsg")
            }
            JSONObject(text)
        } finally {
            conn?.disconnect()
        }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        private const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        private const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        private const val USERINFO_ENDPOINT = "https://www.googleapis.com/oauth2/v2/userinfo"

        private val SCOPES = listOf(
            "https://www.googleapis.com/auth/calendar.readonly",
            "https://www.googleapis.com/auth/contacts.readonly",
            "https://www.googleapis.com/auth/tasks.readonly",
            "https://www.googleapis.com/auth/userinfo.email"
        )

        private const val KEY_CLIENT_ID = "oauth_client_id"
        private const val KEY_CLIENT_SECRET = "oauth_client_secret"
        private const val KEY_ACCESS_TOKEN = "oauth_access_token"
        private const val KEY_REFRESH_TOKEN = "oauth_refresh_token"
        private const val KEY_EXPIRES_AT_MS = "oauth_expires_at_ms"
        private const val KEY_ACCOUNT_EMAIL = "oauth_account_email"
    }
}
