package com.plinth.clock.calendar

import org.json.JSONObject
import java.security.MessageDigest

data class GoogleOAuthConfig(
    val clientId: String,
    val clientSecret: String
)

data class PendingAuthSession(
    val authUrl: String,
    val redirectUri: String,
    val codeVerifier: String,
    val state: String
)

object GoogleOAuthParser {

    /**
     * Parses Google Cloud downloaded client_secret_*.json ("installed" or "web" block)
     * or raw {"client_id": ..., "client_secret": ...}.
     */
    fun parseClientCredentialsJson(rawJson: String): GoogleOAuthConfig? {
        return try {
            val root = JSONObject(rawJson.trim())
            val block = when {
                root.has("installed") -> root.optJSONObject("installed")
                root.has("web") -> root.optJSONObject("web")
                else -> root
            } ?: return null

            val clientId = block.optString("client_id", "").trim()
            val clientSecret = block.optString("client_secret", "").trim()
            if (clientId.isEmpty() || clientSecret.isEmpty()) return null
            GoogleOAuthConfig(clientId = clientId, clientSecret = clientSecret)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Extracts authorization code from either a pasted full loopback redirect URL
     * (http://127.0.0.1:49152/callback?code=...&state=...) or a raw authorization code string.
     */
    fun extractCodeFromUserInput(input: String, expectedState: String?): Result<String> {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Authorization code or redirect URL is empty"))
        }

        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://") && !trimmed.contains("code=")) {
            return Result.success(trimmed)
        }

        val queryPart = trimmed.substringAfter('?', trimmed)
        val params = parseQueryParams(queryPart)

        val error = params["error"]
        if (!error.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Google OAuth error: $error"))
        }

        val returnedState = params["state"]
        if (!expectedState.isNullOrBlank() && !returnedState.isNullOrBlank() && returnedState != expectedState) {
            return Result.failure(IllegalStateException("OAuth state mismatch"))
        }

        val code = params["code"]
        if (code.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("No authorization code found in redirect URL"))
        }
        return Result.success(code)
    }

    fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = urlDecode(pair.substring(0, idx))
                val v = urlDecode(pair.substring(idx + 1))
                result[k] = v
            }
        }
        return result
    }

    fun computePkceS256Challenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return base64UrlNoPadding(digest)
    }

    fun base64UrlNoPadding(bytes: ByteArray): String {
        val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val hasB1 = (i + 1) < bytes.size
            val hasB2 = (i + 2) < bytes.size
            val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0

            out.append(table[(b0 ushr 2) and 0x3F])
            out.append(table[((b0 shl 4) or (b1 ushr 4)) and 0x3F])
            if (hasB1) {
                out.append(table[((b1 shl 2) or (b2 ushr 6)) and 0x3F])
            }
            if (hasB2) {
                out.append(table[b2 and 0x3F])
            }
            i += 3
        }
        return out.toString()
    }

    private fun urlDecode(value: String): String =
        java.net.URLDecoder.decode(value, "UTF-8")
}
