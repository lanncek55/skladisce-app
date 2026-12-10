package si.skladisce.app.data

import android.content.Context
import android.content.SharedPreferences
import kotlin.random.Random

data class SyncHeaderInfo(
    val deviceId: String,
    val dbVersion: Int,
    val stateHash: Int,
    val hashHex: String
)

class SyncPrefs internal constructor(
    private val prefs: SharedPreferences,
    private val tokenStore: SecureTokenStore = SecureTokenStore(prefs)
) {
    constructor(context: Context) : this(
        context.getSharedPreferences("skladisce_native_prefs", Context.MODE_PRIVATE)
    )

    fun getDeviceId(): String {
        val existing = prefs.getString(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank() && existing.length == 4) return existing
        val chars = "0123456789abcdef"
        val generated = (0 until 4).map { chars[Random.nextInt(chars.length)] }.joinToString("")
        prefs.edit().putString(KEY_DEVICE_ID, generated).apply()
        return generated
    }

    fun getDbVersion(): Int = prefs.getInt(KEY_DB_VERSION, 1)

    fun getLastLogId(): String {
        return prefs.getString(KEY_LAST_LOG_ID, null) ?: run {
            val initVal = "${getDeviceId()}_init"
            prefs.edit().putString(KEY_LAST_LOG_ID, initVal).apply()
            initVal
        }
    }

    fun bumpMutationVersion(): SyncHeaderInfo {
        val nextVer = getDbVersion() + 1
        val newLogId = "${getDeviceId()}_${System.currentTimeMillis()}_${Random.nextInt(10000)}"
        prefs.edit()
            .putInt(KEY_DB_VERSION, nextVer)
            .putString(KEY_LAST_LOG_ID, newLogId)
            .apply()
        return getSyncHeaderInfo()
    }

    fun getSyncHeaderInfo(): SyncHeaderInfo {
        val devId = getDeviceId()
        val ver = getDbVersion()
        val lastLog = getLastLogId()
        val hash = fnv1a32("${devId}_v${ver}_${lastLog}")
        val unsignedHex = (hash.toLong() and 0xFFFFFFFFL).toString(16).uppercase().padStart(4, '0').takeLast(4)
        return SyncHeaderInfo(
            deviceId = devId,
            dbVersion = ver,
            stateHash = hash,
            hashHex = "#$unsignedHex"
        )
    }

    var lastUsedShelf: String
        get() = prefs.getString(KEY_LAST_SHELF, "") ?: ""
        set(value) { prefs.edit().putString(KEY_LAST_SHELF, value.trim()).apply() }

    var activeScannerWarehouse: String
        get() = prefs.getString(KEY_SCANNER_WH, "spodnje") ?: "spodnje"
        set(value) { prefs.edit().putString(KEY_SCANNER_WH, value.trim().ifEmpty { "spodnje" }).apply() }

    var isInitialSeedDone: Boolean
        get() = prefs.getBoolean(KEY_INITIAL_SEED, false)
        set(value) { prefs.edit().putBoolean(KEY_INITIAL_SEED, value).apply() }

    // --- cPanel Cloud Sync nastavitve & stanje ---
    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, "") ?: ""
        set(value) { prefs.edit().putString(KEY_SERVER_URL, value.trim().trimEnd('/')).apply() }

    var cloudUsername: String
        get() = prefs.getString(KEY_CLOUD_USER, "") ?: ""
        set(value) { prefs.edit().putString(KEY_CLOUD_USER, value.trim()).apply() }

    var cloudDisplayName: String
        get() = prefs.getString(KEY_CLOUD_DISPLAY, "") ?: ""
        set(value) { prefs.edit().putString(KEY_CLOUD_DISPLAY, value.trim()).apply() }

    var cloudUserRole: String
        get() = prefs.getString(KEY_CLOUD_ROLE, "staff") ?: "staff"
        set(value) { prefs.edit().putString(KEY_CLOUD_ROLE, value.trim()).apply() }

    var cloudToken: String
        get() = tokenStore.getToken()
        set(value) {
            if (value.isBlank()) tokenStore.clearToken() else tokenStore.saveToken(value)
        }

    val isCloudLoggedIn: Boolean
        get() = serverUrl.isNotBlank() && cloudToken.isNotBlank()

    var pendingCloudSync: Boolean
        get() = prefs.getBoolean(KEY_PENDING_CLOUD_SYNC, false)
        set(value) { prefs.edit().putBoolean(KEY_PENDING_CLOUD_SYNC, value).apply() }

    var pendingCloudCount: Int
        get() = prefs.getInt(KEY_PENDING_CLOUD_COUNT, 0)
        set(value) { prefs.edit().putInt(KEY_PENDING_CLOUD_COUNT, value.coerceAtLeast(0)).apply() }

    var localMutationSeq: Long
        get() = prefs.getLong(KEY_LOCAL_MUTATION_SEQ, 0L)
        private set(value) { prefs.edit().putLong(KEY_LOCAL_MUTATION_SEQ, value.coerceAtLeast(0L)).apply() }

    var serverClockOffsetMs: Long
        get() = prefs.getLong(KEY_CLOCK_OFFSET_MS, 0L)
        set(value) { prefs.edit().putLong(KEY_CLOCK_OFFSET_MS, value).apply() }

    fun markCloudPendingMutation() {
        val nextCnt = pendingCloudCount + 1
        val nextSeq = localMutationSeq + 1L
        prefs.edit()
            .putBoolean(KEY_PENDING_CLOUD_SYNC, true)
            .putInt(KEY_PENDING_CLOUD_COUNT, nextCnt)
            .putLong(KEY_LOCAL_MUTATION_SEQ, nextSeq)
            .apply()
    }

    fun updateRemainingPending(remaining: Int) {
        val clean = remaining.coerceAtLeast(0)
        prefs.edit()
            .putBoolean(KEY_PENDING_CLOUD_SYNC, clean > 0)
            .putInt(KEY_PENDING_CLOUD_COUNT, clean)
            .apply()
    }

    fun clearCloudPending() {
        prefs.edit()
            .putBoolean(KEY_PENDING_CLOUD_SYNC, false)
            .putInt(KEY_PENDING_CLOUD_COUNT, 0)
            .apply()
    }

    var lastCloudSyncAt: String
        get() = prefs.getString(KEY_LAST_CLOUD_SYNC_AT, "") ?: ""
        set(value) { prefs.edit().putString(KEY_LAST_CLOUD_SYNC_AT, value.trim()).apply() }

    var lastKnownWipeAt: String
        get() = prefs.getString(KEY_LAST_WIPE_AT, "") ?: ""
        set(value) { prefs.edit().putString(KEY_LAST_WIPE_AT, value.trim()).apply() }

    var shelfQrLayoutJson: String
        get() = prefs.getString(KEY_SHELF_QR_LAYOUT, "") ?: ""
        set(value) { prefs.edit().putString(KEY_SHELF_QR_LAYOUT, value).apply() }

    var lastServerHash: String
        get() = prefs.getString(KEY_LAST_SERVER_HASH, "") ?: ""
        set(value) { prefs.edit().putString(KEY_LAST_SERVER_HASH, value.trim()).apply() }

    var cloudAutoSyncEnabled: Boolean
        get() = prefs.getBoolean(KEY_CLOUD_AUTO_SYNC, true)
        set(value) { prefs.edit().putBoolean(KEY_CLOUD_AUTO_SYNC, value).apply() }

    var startScreen: String
        get() = prefs.getString(KEY_START_SCREEN, "home") ?: "home"
        set(value) {
            val clean = if (value == "scanner") "scanner" else "home"
            prefs.edit().putString(KEY_START_SCREEN, clean).apply()
        }

    var auditDraftJson: String
        get() = prefs.getString(KEY_AUDIT_DRAFT_JSON, "") ?: ""
        set(value) { prefs.edit().putString(KEY_AUDIT_DRAFT_JSON, value).apply() }

    fun clearCloudSession(keepUrl: Boolean = true) {
        tokenStore.clearToken()
        prefs.edit().apply {
            if (!keepUrl) {
                remove(KEY_SERVER_URL)
                remove(KEY_LAST_WIPE_AT)
            }
            remove(KEY_CLOUD_USER)
            remove(KEY_CLOUD_DISPLAY)
            remove(KEY_CLOUD_ROLE)
            putBoolean(KEY_PENDING_CLOUD_SYNC, false)
            putInt(KEY_PENDING_CLOUD_COUNT, 0)
            remove(KEY_LAST_CLOUD_SYNC_AT)
            remove(KEY_LAST_SERVER_HASH)
            apply()
        }
    }

    companion object {
        private const val KEY_DEVICE_ID = "skladisce_device_id"
        private const val KEY_DB_VERSION = "skladisce_db_version"
        private const val KEY_LAST_LOG_ID = "skladisce_last_log_id"
        private const val KEY_LAST_SHELF = "skladisce_last_shelf"
        private const val KEY_SCANNER_WH = "skladisce_active_scanner_wh"
        private const val KEY_INITIAL_SEED = "skladisce_initial_seed_done"
        private const val KEY_SERVER_URL = "skladisce_cloud_server_url"
        private const val KEY_CLOUD_USER = "skladisce_cloud_user"
        private const val KEY_CLOUD_DISPLAY = "skladisce_cloud_display"
        private const val KEY_CLOUD_ROLE = "skladisce_cloud_role"
        private const val KEY_PENDING_CLOUD_SYNC = "skladisce_cloud_pending"
        private const val KEY_PENDING_CLOUD_COUNT = "skladisce_cloud_pending_count"
        private const val KEY_LAST_CLOUD_SYNC_AT = "skladisce_cloud_last_sync_at"
        private const val KEY_LAST_WIPE_AT = "skladisce_cloud_last_wipe_at"
        private const val KEY_SHELF_QR_LAYOUT = "skladisce_shelf_qr_layout_v1"
        private const val KEY_LAST_SERVER_HASH = "skladisce_cloud_last_srv_hash"
        private const val KEY_CLOUD_AUTO_SYNC = "skladisce_cloud_auto_sync"
        private const val KEY_LOCAL_MUTATION_SEQ = "skladisce_cloud_local_mut_seq"
        private const val KEY_CLOCK_OFFSET_MS = "skladisce_cloud_clock_offset_ms"
        private const val KEY_START_SCREEN = "skladisce_start_screen"
        private const val KEY_AUDIT_DRAFT_JSON = "skladisce_audit_draft_v2"

        /**
         * Deterministični 32-bit FNV-1a hash (enak kot v db.js za BLE Mesh združljivost)
         */
        fun fnv1a32(input: String): Int {
            var hash = 0x811c9dc5L
            val prime = 0x01000193L
            for (ch in input) {
                hash = hash xor (ch.code.toLong() and 0xFFFFL)
                hash = (hash * prime) and 0xFFFFFFFFL
            }
            return hash.toInt()
        }
    }
}
