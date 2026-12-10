package si.skladisce.app.cloud

import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder

class CloudAuthExpiredException(message: String) : Exception(message)

class CloudApiException(val httpCode: Int, message: String) : Exception(message)

data class CloudHealthResult(
    val ok: Boolean,
    val needsSetup: Boolean,
    val serverTime: String,
    val version: String,
    val hashHex: String
)

data class CloudLoginResult(
    val token: String,
    val username: String,
    val displayName: String,
    val role: String,
    val hashHex: String,
    val serverTime: String
)

data class CloudSyncResponse(
    val serverTime: String,
    val serverHash: String,
    val addedArticles: Int,
    val updatedRecords: Int,
    val deletedRecords: Int = 0,
    val addedLogs: Int,
    val payloadJson: String,
    val serverLastWipeAt: String = ""
)

data class CloudSyncStatusResult(
    val dbVersion: Int,
    val hashHex: String,
    val serverTime: String,
    val lastWipeAt: String,
    val articlesCount: Int
)

data class CloudWipeResult(
    val verified: Boolean,
    val wiped: Boolean,
    val lastWipeAt: String,
    val serverHash: String,
    val serverTime: String
)

/**
 * Čisti HTTPS klient za komunikacijo s cPanel Skladišče strežnikom (api.php).
 */
object CloudApiClient {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000

    fun validateAndNormalizeServerUrl(raw: String): String {
        var trimmed = raw.trim().trimEnd('/')
        require(trimmed.isNotEmpty()) { "Vnesi URL naslov strežnika (npr. https://tvoja-domena.si/skladisce)." }
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed = "https://$trimmed"
        }

        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: throw IllegalArgumentException("Neveljavna oblika URL naslova.")
        val scheme = uri.scheme?.lowercase() ?: ""
        val host = uri.host?.lowercase() ?: ""
        require(host.isNotEmpty()) { "URL naslov mora vsebovati veljavno domeno ali IP." }

        val isLocal = host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2"
        if (scheme == "http" && !isLocal) {
            throw IllegalArgumentException("Zaradi varnosti je za oddaljene cPanel strežnike obvezen HTTPS.")
        }
        if (scheme != "https" && !isLocal) {
            throw IllegalArgumentException("Podprt je samo HTTPS protokol.")
        }
        if (trimmed.endsWith("/api.php", ignoreCase = true)) {
            trimmed = trimmed.dropLast("/api.php".length)
        }
        return trimmed.trimEnd('/')
    }

    suspend fun checkHealth(rawServerUrl: String): CloudHealthResult = withContext(Dispatchers.IO) {
        val base = validateAndNormalizeServerUrl(rawServerUrl)
        val (_, body) = request(base, "health", "GET", token = null, jsonBody = null)
        val root = JsonParser.parseString(body).asJsonObject
        if (!root.bool("ok", false)) {
            throw CloudApiException(500, root.str("error").ifBlank { "Strežnik se ni odzval pravilno." })
        }
        CloudHealthResult(
            ok = true,
            needsSetup = root.bool("needsSetup", false),
            serverTime = root.str("serverTime"),
            version = root.str("version"),
            hashHex = root.str("hashHex")
        )
    }

    suspend fun login(
        rawServerUrl: String,
        username: String,
        password: String,
        deviceId: String,
        deviceName: String
    ): CloudLoginResult = withContext(Dispatchers.IO) {
        val base = validateAndNormalizeServerUrl(rawServerUrl)
        val reqObj = com.google.gson.JsonObject().apply {
            addProperty("username", username.trim())
            addProperty("password", password)
            addProperty("mode", "token")
            addProperty("deviceId", deviceId)
            addProperty("deviceName", deviceName)
        }
        val (_, body) = request(base, "login", "POST", token = null, jsonBody = reqObj.toString())
        val root = JsonParser.parseString(body).asJsonObject
        val userObj = root.getAsJsonObject("user")
        val metaObj = root.getAsJsonObject("syncMeta")
        CloudLoginResult(
            token = root.str("token").also {
                if (it.isBlank()) throw CloudApiException(500, "Strežnik ni vrnil dostopnega žetona.")
            },
            username = userObj?.str("username").orEmpty().ifBlank { username.trim() },
            displayName = userObj?.str("displayName").orEmpty().ifBlank { username.trim() },
            role = userObj?.str("role").orEmpty().ifBlank { "staff" },
            hashHex = metaObj?.str("hashHex").orEmpty(),
            serverTime = metaObj?.str("serverTime").orEmpty()
        )
    }

    suspend fun logout(rawServerUrl: String, token: String) = withContext(Dispatchers.IO) {
        if (rawServerUrl.isBlank() || token.isBlank()) return@withContext
        val base = validateAndNormalizeServerUrl(rawServerUrl)
        runCatching { request(base, "logout", "POST", token = token, jsonBody = "{}") }
    }

    suspend fun sync(rawServerUrl: String, token: String, payloadJson: String): CloudSyncResponse = withContext(Dispatchers.IO) {
        val base = validateAndNormalizeServerUrl(rawServerUrl)
        val (_, body) = request(base, "sync", "POST", token = token, jsonBody = payloadJson)
        val root = JsonParser.parseString(body).asJsonObject
        val stats = root.getAsJsonObject("mergeStats")
        val meta = root.getAsJsonObject("syncMeta")
        val payloadObj = root.getAsJsonObject("payload")
            ?: throw CloudApiException(500, "Strežnik ni vrnil sinhronizacijskih podatkov.")

        CloudSyncResponse(
            serverTime = root.str("serverTime"),
            serverHash = meta?.str("hashHex").orEmpty(),
            addedArticles = stats?.int("addedArticles", 0) ?: 0,
            updatedRecords = stats?.int("updatedRecords", 0) ?: 0,
            deletedRecords = stats?.int("deletedRecords", 0) ?: 0,
            addedLogs = stats?.int("addedLogs", 0) ?: 0,
            payloadJson = payloadObj.toString(),
            serverLastWipeAt = meta?.str("lastWipeAt").orEmpty()
        )
    }

    suspend fun checkSyncStatus(rawServerUrl: String, token: String): CloudSyncStatusResult = withContext(Dispatchers.IO) {
        val base = validateAndNormalizeServerUrl(rawServerUrl)
        val (_, body) = request(base, "sync_status", "GET", token = token, jsonBody = null)
        val root = JsonParser.parseString(body).asJsonObject
        CloudSyncStatusResult(
            dbVersion = root.int("dbVersion", 1),
            hashHex = root.str("hashHex"),
            serverTime = root.str("serverTime"),
            lastWipeAt = root.str("lastWipeAt"),
            articlesCount = root.int("articlesCount", 0)
        )
    }

    suspend fun adminWipeDatabase(
        rawServerUrl: String,
        token: String,
        password: String,
        wipeServer: Boolean
    ): CloudWipeResult = withContext(Dispatchers.IO) {
        val base = validateAndNormalizeServerUrl(rawServerUrl)
        val reqObj = com.google.gson.JsonObject().apply {
            addProperty("password", password)
            addProperty("verifyOnly", !wipeServer)
        }
        val (_, body) = request(base, "admin_wipe_database", "POST", token = token, jsonBody = reqObj.toString())
        val root = JsonParser.parseString(body).asJsonObject
        val meta = root.getAsJsonObject("syncMeta")
        CloudWipeResult(
            verified = root.bool("verified", true),
            wiped = root.bool("wiped", wipeServer),
            lastWipeAt = root.str("lastWipeAt").ifBlank { meta?.str("lastWipeAt").orEmpty() },
            serverHash = meta?.str("hashHex").orEmpty(),
            serverTime = meta?.str("serverTime").orEmpty()
        )
    }

    private fun request(
        baseUrl: String,
        action: String,
        method: String,
        token: String?,
        jsonBody: String?
    ): Pair<Int, String> {
        val endpoint = "$baseUrl/api.php?action=${URLEncoder.encode(action, "UTF-8")}"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            useCaches = false
            setRequestProperty("Accept", "application/json")
            if (!token.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
            if (method != "GET") {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }

        return try {
            if (method != "GET" && jsonBody != null) {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(jsonBody)
                    writer.flush()
                }
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use(BufferedReader::readText).orEmpty()

            if (code == 401) {
                val msg = extractErrorMsg(body).ifBlank { "Seja ali žeton je potekel. Ponovno se prijavi." }
                throw CloudAuthExpiredException(msg)
            }
            if (code !in 200..299) {
                val msg = extractErrorMsg(body).ifBlank { "Napaka strežnika ($code)." }
                throw CloudApiException(code, msg)
            }
            code to body
        } finally {
            conn.disconnect()
        }
    }

    private fun extractErrorMsg(body: String): String {
        if (body.isBlank()) return ""
        return runCatching {
            val obj = JsonParser.parseString(body).asJsonObject
            obj.str("error")
        }.getOrDefault("")
    }

    private fun com.google.gson.JsonObject.str(key: String): String {
        val el = get(key)
        return if (el == null || el.isJsonNull) "" else runCatching { el.asString }.getOrDefault("")
    }

    private fun com.google.gson.JsonObject.int(key: String, default: Int): Int {
        val el = get(key)
        return if (el == null || el.isJsonNull) default else runCatching { el.asInt }.getOrDefault(default)
    }

    private fun com.google.gson.JsonObject.bool(key: String, default: Boolean): Boolean {
        val el = get(key)
        return if (el == null || el.isJsonNull) default else runCatching { el.asBoolean }.getOrDefault(default)
    }
}
