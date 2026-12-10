package si.skladisce.app.cloud

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import si.skladisce.app.data.SyncPrefs
import si.skladisce.app.data.WarehouseRepository
import si.skladisce.app.data.model.WarehouseBusinessLogic
import java.util.concurrent.TimeUnit

enum class CloudSyncState {
    NOT_CONFIGURED,
    OFFLINE,
    OFFLINE_PENDING,
    SYNCING,
    SYNCED,
    AUTH_REQUIRED,
    ERROR
}

data class CloudSyncStatus(
    val state: CloudSyncState = CloudSyncState.NOT_CONFIGURED,
    val isOnline: Boolean = false,
    val pendingChanges: Int = 0,
    val serverUrl: String = "",
    val username: String = "",
    val displayName: String = "",
    val userRole: String = "",
    val lastSyncAt: String = "",
    val serverHash: String = "",
    val autoSyncEnabled: Boolean = true,
    val statusMessage: String = "Strežniška sinhronizacija še ni nastavljena."
)

data class CloudSyncOutcome(
    val ok: Boolean,
    val authExpired: Boolean = false,
    val message: String = ""
)

/**
 * Upravitelj offline-first sinhronizacije med lokalno Room SQLite bazo in cPanel strežnikom.
 * Samodejno zazna povrnitev signala (NetworkCallback + WorkManager) in združi čakajoče spremembe.
 */
class CloudSyncManager(
    private val context: Context,
    private val repository: WarehouseRepository,
    private val prefs: SyncPrefs
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private var debounceJob: Job? = null
    private var foregroundPollJob: Job? = null
    private var lastStatusCheckElapsedMs: Long = 0L
    private var started = false
    private var lastSyncedFlag = false

    private val _status = MutableStateFlow(buildSnapshot(isOnline = isCurrentlyOnline()))
    val status: StateFlow<CloudSyncStatus> = _status.asStateFlow()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            onNetworkChanged()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            onNetworkChanged()
        }

        override fun onLost(network: Network) {
            onNetworkChanged()
        }
    }

    fun start() {
        if (started) return
        started = true
        WarehouseBusinessLogic.clockOffsetMs = prefs.serverClockOffsetMs
        runCatching { connectivityManager.registerDefaultNetworkCallback(networkCallback) }
        refreshStatusSnapshot()
        schedulePeriodicSync()

        if (prefs.isCloudLoggedIn && prefs.cloudAutoSyncEnabled && isCurrentlyOnline()) {
            scheduleDebouncedForegroundSync(delayMs = 1500L, trigger = "startup")
        }
    }

    fun onAppForegrounded() {
        if (!prefs.isCloudLoggedIn || !prefs.cloudAutoSyncEnabled) return
        foregroundPollJob?.cancel()
        foregroundPollJob = scope.launch {
            val nowElapsed = SystemClock.elapsedRealtime()
            val shouldImmediate = !lastSyncedFlag ||
                prefs.pendingCloudSync ||
                (nowElapsed - lastStatusCheckElapsedMs >= 8_000L)
            if (shouldImmediate) {
                pollSyncStatusIfNeeded()
            }
            while (isActive) {
                delay(25_000L)
                pollSyncStatusIfNeeded()
            }
        }
    }

    fun onAppBackgrounded() {
        foregroundPollJob?.cancel()
        foregroundPollJob = null
    }

    private suspend fun pollSyncStatusIfNeeded() {
        if (!prefs.isCloudLoggedIn || !prefs.cloudAutoSyncEnabled || !isCurrentlyOnline()) return
        if (syncMutex.isLocked) return
        lastStatusCheckElapsedMs = SystemClock.elapsedRealtime()
        runCatching {
            val tBefore = System.currentTimeMillis()
            val status = CloudApiClient.checkSyncStatus(prefs.serverUrl, prefs.cloudToken)
            val tAfter = System.currentTimeMillis()
            calibrateClockOffset(status.serverTime, tBefore, tAfter)

            val wipeChanged = status.lastWipeAt.isNotBlank() && status.lastWipeAt != prefs.lastKnownWipeAt
            val hashChanged = status.hashHex.isNotBlank() && status.hashHex != prefs.lastServerHash
            if (prefs.pendingCloudSync || wipeChanged || hashChanged) {
                syncNow("remote_change")
            }
        }
    }

    private fun calibrateClockOffset(serverTimeIso: String, reqStartMs: Long, reqEndMs: Long) {
        val srvMs = WarehouseRepository.parseIsoMillis(serverTimeIso)
        if (srvMs <= 0L) return
        val rttMid = reqStartMs + ((reqEndMs - reqStartMs).coerceAtLeast(0L) / 2L)
        val offset = srvMs - rttMid
        prefs.serverClockOffsetMs = offset
        WarehouseBusinessLogic.clockOffsetMs = offset
    }

    fun isCurrentlyOnline(): Boolean {
        return runCatching {
            val net = connectivityManager.activeNetwork ?: return@runCatching false
            val caps = connectivityManager.getNetworkCapabilities(net) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.getOrElse {
            runCatching {
                val net = connectivityManager.activeNetwork ?: return@runCatching false
                val caps = connectivityManager.getNetworkCapabilities(net) ?: return@runCatching false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }.getOrDefault(false)
        }
    }

    private fun onNetworkChanged() {
        val online = isCurrentlyOnline()
        refreshStatusSnapshot(onlineOverride = online)
        if (online && prefs.isCloudLoggedIn && prefs.cloudAutoSyncEnabled) {
            if (prefs.pendingCloudSync || !lastSyncedFlag) {
                scheduleDebouncedForegroundSync(delayMs = 1200L, trigger = "signal_restored")
            }
        }
    }

    fun onLocalDatabaseMutated() {
        if (!prefs.isCloudLoggedIn) {
            refreshStatusSnapshot()
            return
        }
        prefs.markCloudPendingMutation()
        val online = isCurrentlyOnline()
        refreshStatusSnapshot(onlineOverride = online)
        if (online && prefs.cloudAutoSyncEnabled) {
            // Sprednji debounce združi zaporedne skene v 1 klic; WorkManager z zamikom pa služi kot varnostno sidro ob zaprtju aplikacije
            scheduleDebouncedForegroundSync(delayMs = 1500L, trigger = "local_mutation")
            enqueuePushWork(delaySeconds = 15L)
        } else {
            enqueuePushWork(delaySeconds = 0L)
        }
    }

    private fun scheduleDebouncedForegroundSync(delayMs: Long, trigger: String) {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(delayMs)
            syncNow(trigger)
        }
    }

    private fun enqueuePushWork(delaySeconds: Long = 0L) {
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val builder = OneTimeWorkRequestBuilder<CloudSyncWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            if (delaySeconds > 0L) {
                builder.setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            }
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_UNIQUE_PUSH,
                ExistingWorkPolicy.REPLACE,
                builder.build()
            )
        }
    }

    private fun cancelPushWork() {
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_UNIQUE_PUSH)
        }
    }

    fun schedulePeriodicSync() {
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val work = PeriodicWorkRequestBuilder<CloudSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_PERIODIC_SYNC,
                ExistingPeriodicWorkPolicy.KEEP,
                work
            )
        }
    }

    suspend fun testConnection(rawUrl: String): CloudSyncOutcome {
        return runCatching {
            val norm = CloudApiClient.validateAndNormalizeServerUrl(rawUrl)
            val health = CloudApiClient.checkHealth(norm)
            val msg = if (health.needsSetup) {
                "Strežnik dosegljiv (${health.version}), najprej odpri spletni naslov v brskalniku za prvo nastavitev skrbnika."
            } else {
                "Strežnik dosegljiv (${health.version}, hash ${health.hashHex}). Pripravljen za prijavo."
            }
            CloudSyncOutcome(ok = true, message = msg)
        }.getOrElse { e ->
            CloudSyncOutcome(ok = false, message = e.message ?: "Strežnik ni dosegljiv.")
        }
    }

    suspend fun login(rawUrl: String, username: String, password: String): CloudSyncOutcome {
        return runCatching {
            val cleanUrl = CloudApiClient.validateAndNormalizeServerUrl(rawUrl)
            val devName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android Skladišče" }
            val tBefore = System.currentTimeMillis()
            val loginRes = CloudApiClient.login(
                rawServerUrl = cleanUrl,
                username = username,
                password = password,
                deviceId = prefs.getDeviceId(),
                deviceName = devName
            )
            val tAfter = System.currentTimeMillis()
            calibrateClockOffset(loginRes.serverTime, tBefore, tAfter)

            prefs.serverUrl = cleanUrl
            prefs.cloudToken = loginRes.token
            prefs.cloudUsername = loginRes.username
            prefs.cloudDisplayName = loginRes.displayName
            prefs.cloudUserRole = loginRes.role
            prefs.markCloudPendingMutation()
            schedulePeriodicSync()

            val syncRes = syncNow("initial_login")
            onAppForegrounded()
            if (syncRes.ok) {
                CloudSyncOutcome(ok = true, message = "Prijava in sinhronizacija uspešni (${loginRes.displayName}).")
            } else {
                CloudSyncOutcome(ok = true, message = "Prijava uspešna; sinhronizacija bo stekla ob povezavi.")
            }
        }.getOrElse { e ->
            refreshStatusSnapshot(errorOverride = e.message)
            CloudSyncOutcome(ok = false, message = e.message ?: "Napaka pri prijavi.")
        }
    }

    suspend fun logout() {
        val url = prefs.serverUrl
        val tok = prefs.cloudToken
        onAppBackgrounded()
        runCatching { CloudApiClient.logout(url, tok) }
        prefs.clearCloudSession(keepUrl = true)
        lastSyncedFlag = false
        cancelPushWork()
        refreshStatusSnapshot()
    }

    fun setAutoSyncEnabled(enabled: Boolean) {
        prefs.cloudAutoSyncEnabled = enabled
        refreshStatusSnapshot()
        if (enabled && prefs.isCloudLoggedIn && isCurrentlyOnline()) {
            scheduleDebouncedForegroundSync(delayMs = 500L, trigger = "auto_enabled")
        }
    }

    suspend fun syncNow(trigger: String = "manual"): CloudSyncOutcome {
        if (!prefs.isCloudLoggedIn) {
            val state = if (prefs.serverUrl.isNotBlank()) CloudSyncState.AUTH_REQUIRED else CloudSyncState.NOT_CONFIGURED
            refreshStatusSnapshot(stateOverride = state)
            return CloudSyncOutcome(ok = false, authExpired = state == CloudSyncState.AUTH_REQUIRED, message = "Prijava v strežnik je obvezna.")
        }

        val online = isCurrentlyOnline()
        if (!online) {
            refreshStatusSnapshot(onlineOverride = false)
            enqueuePushWork(delaySeconds = 0L)
            return CloudSyncOutcome(ok = false, message = "Ni omrežnega signala. Spremembe bodo poslane samodejno ob povrnitvi signala.")
        }

        return syncMutex.withLock {
            lastStatusCheckElapsedMs = SystemClock.elapsedRealtime()
            _status.value = buildSnapshot(
                isOnline = true,
                stateOverride = CloudSyncState.SYNCING,
                msgOverride = "Sinhroniziram s strežnikom..."
            )
            try {
                // Zajemi zaporedno številko lokalnih mutacij PRED pošiljanjem, da ne pobrišemo vmesnih sprememb med klicem HTTP
                val seqBeforeSync = prefs.localMutationSeq
                val reqStartMs = System.currentTimeMillis()
                val payload = repository.getCloudSyncPayloadJson()
                val res = CloudApiClient.sync(prefs.serverUrl, prefs.cloudToken, payload)
                val reqEndMs = System.currentTimeMillis()
                calibrateClockOffset(res.serverTime, reqStartMs, reqEndMs)

                val srvWipeMs = WarehouseRepository.parseIsoMillis(res.serverLastWipeAt)
                val localWipeMs = WarehouseRepository.parseIsoMillis(prefs.lastKnownWipeAt)
                val remoteWipeApplied = srvWipeMs > 0L && srvWipeMs > localWipeMs
                if (remoteWipeApplied) {
                    repository.clearAllWarehouseData(wipeTimestamp = res.serverLastWipeAt, notifyRemote = false)
                }

                val merge = repository.mergeSyncPayloadJson(res.payloadJson, fromCloudSync = true)
                if (res.serverLastWipeAt.isNotBlank() && srvWipeMs >= localWipeMs) {
                    prefs.lastKnownWipeAt = res.serverLastWipeAt
                }

                prefs.lastCloudSyncAt = res.serverTime
                if (res.serverHash.isNotBlank()) {
                    prefs.lastServerHash = res.serverHash
                }
                lastSyncedFlag = true

                val hasMidFlightChanges = !remoteWipeApplied && prefs.localMutationSeq > seqBeforeSync
                if (!hasMidFlightChanges) {
                    prefs.clearCloudPending()
                    cancelPushWork()
                } else {
                    val remaining = (prefs.localMutationSeq - seqBeforeSync).toInt().coerceAtLeast(1)
                    prefs.updateRemainingPending(remaining)
                    if (prefs.cloudAutoSyncEnabled) {
                        scheduleDebouncedForegroundSync(delayMs = 800L, trigger = "mid_flight_followup")
                        enqueuePushWork(delaySeconds = 15L)
                    } else {
                        enqueuePushWork(delaySeconds = 0L)
                    }
                }

                val delPart = if (merge.deletedRecords > 0) ", -${merge.deletedRecords} izbr." else ""
                val summaryMsg = if (remoteWipeApplied) {
                    "Sinhronizirano: strežniška baza je bila izbrisana; lokalni podatki so usklajeni."
                } else {
                    "Sinhronizirano ($trigger): +${merge.addedArticles} art., ${merge.updatedRecords} posodobitev$delPart, +${merge.addedLogs} premikov."
                }
                _status.value = buildSnapshot(
                    isOnline = true,
                    stateOverride = CloudSyncState.SYNCED,
                    msgOverride = summaryMsg
                )
                CloudSyncOutcome(ok = true, message = summaryMsg)
            } catch (authErr: CloudAuthExpiredException) {
                prefs.cloudToken = ""
                _status.value = buildSnapshot(
                    isOnline = true,
                    stateOverride = CloudSyncState.AUTH_REQUIRED,
                    msgOverride = authErr.message ?: "Potrebna je ponovna prijava."
                )
                CloudSyncOutcome(ok = false, authExpired = true, message = authErr.message ?: "Potrebna prijava.")
            } catch (e: Exception) {
                if (prefs.pendingCloudSync) {
                    enqueuePushWork(delaySeconds = 0L)
                }
                val errMsg = e.message ?: "Napaka pri sinhronizaciji."
                _status.value = buildSnapshot(
                    isOnline = isCurrentlyOnline(),
                    stateOverride = if (!isCurrentlyOnline()) {
                        if (prefs.pendingCloudSync) CloudSyncState.OFFLINE_PENDING else CloudSyncState.OFFLINE
                    } else {
                        CloudSyncState.ERROR
                    },
                    msgOverride = errMsg
                )
                CloudSyncOutcome(ok = false, message = errMsg)
            }
        }
    }

    suspend fun wipeDatabaseWithAdminPassword(
        adminPassword: String,
        wipeServer: Boolean
    ): CloudSyncOutcome {
        if (!prefs.isCloudLoggedIn) {
            val state = if (prefs.serverUrl.isNotBlank()) CloudSyncState.AUTH_REQUIRED else CloudSyncState.NOT_CONFIGURED
            refreshStatusSnapshot(stateOverride = state)
            return CloudSyncOutcome(ok = false, authExpired = state == CloudSyncState.AUTH_REQUIRED, message = "Prijava v strežnik je obvezna.")
        }
        if (!prefs.cloudUserRole.equals("admin", ignoreCase = true)) {
            return CloudSyncOutcome(ok = false, message = "Za brisanje celotne baze je potrebna prijava s skrbniškim (admin) računom.")
        }
        if (!isCurrentlyOnline()) {
            refreshStatusSnapshot(onlineOverride = false)
            return CloudSyncOutcome(ok = false, message = "Za preverjanje skrbniškega gesla je potrebna spletna povezava.")
        }
        if (adminPassword.isEmpty()) {
            return CloudSyncOutcome(ok = false, message = "Vnesi geslo skrbnika.")
        }

        return syncMutex.withLock {
            try {
                val res = CloudApiClient.adminWipeDatabase(
                    rawServerUrl = prefs.serverUrl,
                    token = prefs.cloudToken,
                    password = adminPassword,
                    wipeServer = wipeServer
                )
                repository.clearAllWarehouseData(
                    wipeTimestamp = if (wipeServer) res.lastWipeAt.ifBlank { null } else null,
                    notifyRemote = false
                )
                if (wipeServer && res.serverTime.isNotBlank()) {
                    prefs.lastCloudSyncAt = res.serverTime
                }
                if (res.serverHash.isNotBlank()) {
                    prefs.lastServerHash = res.serverHash
                }
                if (wipeServer) {
                    cancelPushWork()
                }
                val msg = if (wipeServer) {
                    "Celotna baza (strežnik in lokalno) je bila izbrisana."
                } else {
                    "Lokalna baza na napravi je bila izbrisana."
                }
                _status.value = buildSnapshot(
                    isOnline = true,
                    stateOverride = CloudSyncState.SYNCED,
                    msgOverride = msg
                )
                CloudSyncOutcome(ok = true, message = msg)
            } catch (authErr: CloudAuthExpiredException) {
                prefs.cloudToken = ""
                _status.value = buildSnapshot(
                    isOnline = true,
                    stateOverride = CloudSyncState.AUTH_REQUIRED,
                    msgOverride = authErr.message ?: "Potrebna je ponovna prijava."
                )
                CloudSyncOutcome(ok = false, authExpired = true, message = authErr.message ?: "Potrebna prijava.")
            } catch (e: Exception) {
                val errMsg = e.message ?: "Brisanje baze ni uspelo."
                CloudSyncOutcome(ok = false, message = errMsg)
            }
        }
    }

    private fun refreshStatusSnapshot(
        onlineOverride: Boolean? = null,
        stateOverride: CloudSyncState? = null,
        errorOverride: String? = null
    ) {
        _status.value = buildSnapshot(
            isOnline = onlineOverride ?: isCurrentlyOnline(),
            stateOverride = stateOverride,
            msgOverride = errorOverride
        )
    }

    private fun buildSnapshot(
        isOnline: Boolean,
        stateOverride: CloudSyncState? = null,
        msgOverride: String? = null
    ): CloudSyncStatus {
        val pending = prefs.pendingCloudCount
        val hasPending = prefs.pendingCloudSync || pending > 0
        val computedState = stateOverride ?: when {
            prefs.serverUrl.isBlank() -> CloudSyncState.NOT_CONFIGURED
            prefs.cloudToken.isBlank() -> CloudSyncState.AUTH_REQUIRED
            !isOnline && hasPending -> CloudSyncState.OFFLINE_PENDING
            !isOnline -> CloudSyncState.OFFLINE
            else -> CloudSyncState.SYNCED
        }

        val defaultMsg = when (computedState) {
            CloudSyncState.NOT_CONFIGURED -> "Strežniška sinhronizacija še ni nastavljena."
            CloudSyncState.AUTH_REQUIRED -> "Potrebna je prijava v strežnik (${prefs.serverUrl})."
            CloudSyncState.OFFLINE_PENDING -> "Brez signala · Čaka $pending sprememb za samodejni prenos."
            CloudSyncState.OFFLINE -> "Brez signala · Aplikacija deluje lokalno (offline)."
            CloudSyncState.SYNCING -> "Sinhroniziram s strežnikom..."
            CloudSyncState.SYNCED -> if (hasPending) {
                "Povezan · V vrsti za prenos ($pending)"
            } else {
                "Povezan s strežnikom (${prefs.lastServerHash.ifBlank { "OK" }})"
            }
            CloudSyncState.ERROR -> "Napaka pri zadnji sinhronizaciji."
        }

        return CloudSyncStatus(
            state = computedState,
            isOnline = isOnline,
            pendingChanges = pending,
            serverUrl = prefs.serverUrl,
            username = prefs.cloudUsername,
            displayName = prefs.cloudDisplayName,
            userRole = prefs.cloudUserRole,
            lastSyncAt = prefs.lastCloudSyncAt,
            serverHash = prefs.lastServerHash,
            autoSyncEnabled = prefs.cloudAutoSyncEnabled,
            statusMessage = msgOverride ?: defaultMsg
        )
    }

    companion object {
        private const val WORK_UNIQUE_PUSH = "skladisce_cloud_sync_push"
        private const val WORK_PERIODIC_SYNC = "skladisce_cloud_periodic_sync"
    }
}
