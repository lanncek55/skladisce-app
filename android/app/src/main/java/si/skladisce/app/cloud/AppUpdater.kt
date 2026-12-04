package si.skladisce.app.cloud

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class AppReleaseInfo(
    val versionCode: Int,
    val versionName: String,
    val changelog: String,
    val mandatory: Boolean,
    val sha256: String,
    val sizeBytes: Long,
    val fileName: String,
    val uploadedAt: String
)

data class AppUpdateCheckResult(
    val hasRelease: Boolean,
    val updateAvailable: Boolean,
    val release: AppReleaseInfo?
)

data class OtaUpdateUiState(
    val isChecking: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadProgress: Int = 0,
    val updateAvailable: Boolean = false,
    val availableRelease: AppReleaseInfo? = null,
    val showPromptDialog: Boolean = false,
    val statusMessage: String = "Preveri za posodobitve prek cPanel strežnika.",
    val errorMessage: String? = null,
    val pendingInstallFile: File? = null,
    val needsUnknownSourcesPermission: Boolean = false
)

/**
 * Samoposodabljanje (OTA) prek lastnega HTTPS cPanel strežnika z obveznim SHA-256 preverjanjem.
 */
object AppUpdater {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 60_000
    private const val OTA_DIR_NAME = "ota"
    private const val TARGET_APK_NAME = "Skladisce-update.apk"

    fun cleanupCachedApks(context: Context) {
        runCatching {
            val dir = File(context.cacheDir, OTA_DIR_NAME)
            if (dir.exists()) {
                dir.listFiles()?.forEach { it.delete() }
            }
        }
    }

    fun parseUpdateCheckJson(json: String, currentVersionCode: Int): AppUpdateCheckResult {
        val root = JsonParser.parseString(json).asJsonObject
        val ok = root.get("ok")?.takeIf { !it.isJsonNull }?.asBoolean ?: true
        if (!ok) {
            val err = root.get("error")?.takeIf { !it.isJsonNull }?.asString ?: "Napaka pri preverjanju posodobitev."
            throw CloudApiException(500, err)
        }
        val hasRelease = root.get("hasRelease")?.takeIf { !it.isJsonNull }?.asBoolean ?: false
        val relEl = root.get("release")?.takeIf { it.isJsonObject }?.asJsonObject
        if (!hasRelease || relEl == null) {
            return AppUpdateCheckResult(hasRelease = false, updateAvailable = false, release = null)
        }

        val vCode = relEl.get("versionCode")?.takeIf { !it.isJsonNull }?.asInt ?: 0
        val vName = relEl.get("versionName")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        val changelog = relEl.get("changelog")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        val mandatory = relEl.get("mandatory")?.takeIf { !it.isJsonNull }?.asBoolean ?: false
        val sha256 = relEl.get("sha256")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        val sizeBytes = relEl.get("sizeBytes")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
        val fileName = relEl.get("fileName")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        val uploadedAt = relEl.get("uploadedAt")?.takeIf { !it.isJsonNull }?.asString.orEmpty()

        val release = AppReleaseInfo(
            versionCode = vCode,
            versionName = vName,
            changelog = changelog,
            mandatory = mandatory,
            sha256 = sha256,
            sizeBytes = sizeBytes,
            fileName = fileName,
            uploadedAt = uploadedAt
        )
        val serverFlag = root.get("updateAvailable")?.takeIf { !it.isJsonNull }?.asBoolean
        val updateAvailable = (vCode > currentVersionCode) && (serverFlag ?: true)
        return AppUpdateCheckResult(
            hasRelease = true,
            updateAvailable = updateAvailable,
            release = release
        )
    }

    fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(8192)
        BufferedInputStream(FileInputStream(file)).use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun verifyFileSha256(file: File, expectedSha256: String): Boolean {
        val cleanExpected = expectedSha256.trim().lowercase()
        if (!file.exists() || !cleanExpected.matches(Regex("^[0-9a-f]{64}$"))) {
            return false
        }
        return computeFileSha256(file).equals(cleanExpected, ignoreCase = true)
    }

    suspend fun checkForUpdate(
        rawServerUrl: String,
        token: String,
        currentVersionCode: Int
    ): AppUpdateCheckResult = withContext(Dispatchers.IO) {
        val base = CloudApiClient.validateAndNormalizeServerUrl(rawServerUrl)
        val endpoint = "$base/api.php?action=app_update_check&currentVersionCode=$currentVersionCode"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            useCaches = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer $token")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val body = stream?.bufferedReader(Charsets.UTF_8)?.readText().orEmpty()
            if (code == 401) throw CloudAuthExpiredException("Seja je potekla. Ponovno se prijavi.")
            if (code !in 200..299) throw CloudApiException(code, "Napaka preverjanja posodobitev ($code).")
            parseUpdateCheckJson(body, currentVersionCode)
        } finally {
            conn.disconnect()
        }
    }

    suspend fun downloadAndVerifyApk(
        context: Context,
        rawServerUrl: String,
        token: String,
        release: AppReleaseInfo,
        onProgress: (Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val base = CloudApiClient.validateAndNormalizeServerUrl(rawServerUrl)
        val endpoint = "$base/api.php?action=app_update_download"
        val dir = File(context.cacheDir, OTA_DIR_NAME).apply { mkdirs() }
        val partFile = File(dir, "$TARGET_APK_NAME.part").apply { if (exists()) delete() }
        val finalFile = File(dir, TARGET_APK_NAME)

        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            useCaches = false
            setRequestProperty("Authorization", "Bearer $token")
        }
        try {
            val code = conn.responseCode
            if (code == 401) throw CloudAuthExpiredException("Seja je potekla. Ponovno se prijavi.")
            if (code !in 200..299) {
                val errBody = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.readText().orEmpty()
                throw CloudApiException(code, "Prenos posodobitve ni uspel ($code): ${errBody.take(120)}")
            }

            val totalBytes = if (conn.contentLengthLong > 0L) conn.contentLengthLong else release.sizeBytes
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16 * 1024)
            var downloaded = 0L
            var lastPct = -1

            conn.inputStream.use { input ->
                FileOutputStream(partFile).use { out ->
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        digest.update(buf, 0, read)
                        downloaded += read
                        if (totalBytes > 0L) {
                            val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                    out.flush()
                }
            }

            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actualSha.equals(release.sha256.trim(), ignoreCase = true)) {
                partFile.delete()
                throw IllegalStateException("SHA-256 preverjanje prenesenega APK-ja ni uspelo.")
            }

            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }
            onProgress(100)
            finalFile
        } catch (t: Throwable) {
            partFile.delete()
            throw t
        } finally {
            conn.disconnect()
        }
    }

    fun canRequestInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun launchApkInstall(context: Context, apkFile: File): Boolean {
        if (!canRequestInstallPackages(context)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(settingsIntent)
            }
            return false
        }

        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        return true
    }
}
