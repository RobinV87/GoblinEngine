package com.goblinengine.android.sync

import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.goblinengine.sync.ArchiveStore
import com.goblinengine.sync.ArchiveVault
import com.goblinengine.sync.StandardArchivePreview
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import com.goblinengine.sync.VaultArchiveEntry
import com.goblinengine.sync.SnapshotClient
import com.goblinengine.sync.SnapshotEnvelope
import com.goblinengine.sync.SyncAdapter
import com.goblinengine.sync.SyncCoordinator
import com.goblinengine.sync.SyncHttpError
import com.goblinengine.sync.SyncOutcome
import com.goblinengine.sync.SyncPhase
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Implement on the consumer Application. WorkManager can start a fresh process
 * without any activity; the adapter must work there and coordinate DB snapshots
 * with the app's normal writes. Use only one process for sync operations. */
interface GoblinSyncHost {
    val syncAppId: String
    fun syncAdapter(): SyncAdapter
}

class GoblinSync(context: Context) {
    private val context = context.applicationContext
    private val host = this.context as? GoblinSyncHost
        ?: error("Application must implement GoblinSyncHost")
    private val app = host.syncAppId.also(SnapshotEnvelope::validateApp)
    private val store = SyncSettingsStore(this.context, app)
    private val periodicName = "goblinsync.periodic.$app"
    private val launchName = "goblinsync.launch.$app"
    private val driveName = "goblinsync.drive.$app"
    private val driveSettings = DriveBackupSettings(this.context, app)
    private val localSettings = LocalBackupSettings(this.context, app)
    private val localName = "goblinsync.local.$app"
    private val nasSettings = NasBackupSettings(this.context, app)
    private val nasName = "goblinsync.nas.$app"

    // All operations are serialized within the app process, including manual
    // recovery and changes to connection settings. Do not call on the UI thread.
    companion object {
        private val lock = Any()
        fun settingsIntent(context: Context) = Intent(context, SyncSettingsActivity::class.java)
    }

    fun status(): AndroidSyncStatus = synchronized(lock) {
        store.load()?.status() ?: AndroidSyncStatus()
    }

    fun connect(endpoint: String, token: String, recoveryKey: String): AndroidSyncStatus = synchronized(lock) {
        check(store.load() == null) { "Disconnect before changing vault" }
        val client = SnapshotClient(endpoint.trim(), token.trim())
        val key = SnapshotEnvelope.decodeRecoveryKey(recoveryKey.trim())
        try {
            val remote = client.latestRevision(app)
            // Authenticate an existing snapshot before trusting this key.
            if (remote > 0) client.pull(app, key, remote)
            val settings = VaultSettings(endpoint.trim(), token.trim(), recoveryKey.trim(),
                phase = if (remote > 0) SyncPhase.REMOTE_CHANGED else SyncPhase.NEVER,
                remoteRevision = remote)
            store.save(settings)
            schedule(settings.options)
            settings.status()
        } finally { key.fill(0) }
    }

    fun configure(options: SyncOptions): AndroidSyncStatus = synchronized(lock) {
        val settings = requireSettings().withOptions(options)
        store.save(settings)
        schedule(options)
        settings.status()
    }

    fun disconnect() = synchronized(lock) {
        // Explicit local disconnection does not delete vault snapshots or app data.
        WorkManager.getInstance(context).cancelUniqueWork(periodicName)
        WorkManager.getInstance(context).cancelUniqueWork(launchName)
        store.delete()
    }

    private fun constraints(options: SyncOptions) = Constraints.Builder()
        .setRequiredNetworkType(if (options.unmeteredOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresCharging(options.chargingOnly).build()

    private fun schedule(options: SyncOptions) {
        val manager = WorkManager.getInstance(context)
        if (!options.automatic) {
            manager.cancelUniqueWork(periodicName)
            manager.cancelUniqueWork(launchName)
            return
        }
        val request = PeriodicWorkRequest.Builder(SyncWorker::class.java, options.intervalHours.toLong(), TimeUnit.HOURS)
            .setConstraints(constraints(options))
            .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        manager.enqueueUniquePeriodicWork(periodicName, ExistingPeriodicWorkPolicy.UPDATE, request)
        if (!options.onLaunch) manager.cancelUniqueWork(launchName)
    }

    /** Call on a worker thread from app startup. Never runs for an unconfigured
     * app; the queued job contains no tokens, keys or backup bytes. */
    fun enqueueOnLaunch() = synchronized(lock) {
        val settings = store.load() ?: return@synchronized
        if (!settings.options.automatic || !settings.options.onLaunch) return@synchronized
        val request = OneTimeWorkRequest.Builder(SyncWorker::class.java)
            .setConstraints(constraints(settings.options))
            .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        WorkManager.getInstance(context).enqueueUniqueWork(launchName, ExistingWorkPolicy.KEEP, request)
    }

    private fun requireSettings() = store.load() ?: error("GoblinSync is not configured")

    fun checkRemote(): AndroidSyncStatus = synchronized(lock) {
        val settings = requireSettings()
        try {
            val revision = SnapshotClient(settings.endpoint, settings.token).latestRevision(app)
            require(revision >= settings.checkpoint.revision) { "Server history regressed" }
            val phase = if (revision > settings.checkpoint.revision) SyncPhase.REMOTE_CHANGED
                else if (settings.phase == SyncPhase.REMOTE_CHANGED) SyncPhase.NEVER else settings.phase
            settings.withState(settings.checkpoint, phase, revision, settings.lastSuccessMillis).also(store::save).status()
        } catch (e: Exception) { recordFailure(settings, e) }
    }

    private fun recordFailure(settings: VaultSettings, e: Exception): AndroidSyncStatus {
        val retryable = e is IOException || e is SyncHttpError && (e.status == 408 || e.status == 429 || e.status in 500..599 && e.status != 507)
        val message = when {
            e is SyncHttpError && e.status == 401 -> "Access token rejected. Check your server credentials."
            e is SyncHttpError && e.status == 507 -> "Vault quota reached. No history was deleted."
            e is SyncHttpError && e.status == 501 -> "Update the GoblinSync server to S2."
            e is javax.crypto.AEADBadTagException -> "Snapshot authentication failed. Check your recovery key."
            retryable -> "Connection or storage temporarily unavailable."
            else -> "Sync stopped safely. Check the server and app backup compatibility."
        }
        val phase = if (retryable && !(e is SyncHttpError && e.status == 501)) SyncPhase.RETRY else SyncPhase.ERROR
        return settings.withState(settings.checkpoint, phase, settings.remoteRevision,
            settings.lastSuccessMillis, message).also(store::save).status()
    }

    private fun operate(background: Boolean, action: (VaultSettings, ByteArray, SyncAdapter, SnapshotClient) -> SyncOutcome): AndroidSyncStatus = synchronized(lock) {
        val settings = store.load() ?: return@synchronized AndroidSyncStatus()
        if (background && !settings.options.automatic) return@synchronized settings.status()
        val key = SnapshotEnvelope.decodeRecoveryKey(settings.recoveryKey)
        try {
            val outcome = action(settings, key, host.syncAdapter(), SnapshotClient(settings.endpoint, settings.token))
            val success = outcome.phase in setOf(SyncPhase.UP_TO_DATE, SyncPhase.BACKED_UP, SyncPhase.RECOVERED)
            settings.withState(outcome.checkpoint, outcome.phase, outcome.remoteRevision,
                if (success) System.currentTimeMillis() else settings.lastSuccessMillis).also(store::save).status()
        } catch (e: Exception) { recordFailure(settings, e) }
        finally { key.fill(0) }
    }

    // Drive and future archive providers have independent histories. Never
    // change the server checkpoint or schedule a server job from these calls.
    internal fun listArchives(provider: ArchiveStore): List<VaultArchiveEntry> =
        synchronized(lock) { ArchiveVault.list(app, provider) }

    internal fun backupStandardArchive(provider: ArchiveStore): VaultArchiveEntry = synchronized(lock) {
        ArchiveVault.backupStandardVerified(app, host.syncAdapter(), provider)
    }

    internal fun backupDriveNow(provider: DriveArchiveStore, accountHash: String): VaultArchiveEntry = synchronized(lock) {
        val entry = ArchiveVault.backupStandardVerified(app, host.syncAdapter(), provider)
        val state = driveSettings.load()
        if (accountHash.isNotBlank() && (state.accountHash.isEmpty() || state.accountHash == accountHash)) {
            driveSettings.save(state.copy(accountHash = accountHash, lastVerifiedMillis = System.currentTimeMillis(),
                message = "Backup uploaded and read-back verified."))
        }
        entry
    }

    private fun nasProvider(destination: NasDestination): NasArchiveStore = NasArchiveStore(
        when (destination.protocol) {
            NasProtocol.SMB -> SmbNasTransport(destination)
            NasProtocol.WEBDAV -> WebDavNasTransport(destination)
        })

    internal fun nasStatus(): NasBackupState? = synchronized(lock) { nasSettings.load() }

    internal fun testNas(destination: NasDestination): Int = synchronized(lock) {
        nasProvider(destination).candidateCount(app)
    }

    /** Test connectivity before storing consent. Changing a destination always
     * disables the schedule and clears the previous verified-upload checkpoint. */
    internal fun connectNas(destination: NasDestination): NasBackupState = synchronized(lock) {
        nasProvider(destination).candidateCount(app)
        val state = NasBackupState(destination, message = "Directory listing succeeded. Verify write access with a manual backup.")
        nasSettings.save(state)
        WorkManager.getInstance(context).cancelUniqueWork(nasName)
        state
    }

    internal fun nasArchives(): List<VaultArchiveEntry> = synchronized(lock) {
        val state = requireNotNull(nasSettings.load()) { "Connect network storage first" }
        ArchiveVault.list(app, nasProvider(state.destination))
    }

    internal fun configureNas(hours: Int, limit: Int, unmetered: Boolean): NasBackupState = synchronized(lock) {
        val old = requireNotNull(nasSettings.load())
        val state = old.copy(enabled = true, intervalHours = hours, archiveLimit = limit,
            unmeteredOnly = unmetered, message = "Automatic network metadata backups enabled.")
        nasSettings.save(state)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (unmetered) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresStorageNotLow(true).build()
        val request = PeriodicWorkRequest.Builder(NasBackupWorker::class.java, hours.toLong(), TimeUnit.HOURS)
            .setConstraints(constraints).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(nasName, ExistingPeriodicWorkPolicy.UPDATE, request)
        state
    }

    internal fun disableNas() = synchronized(lock) {
        val old = nasSettings.load()
        if (old != null) nasSettings.save(old.copy(enabled = false, message = "Automatic backup disabled. Files retained."))
        WorkManager.getInstance(context).cancelUniqueWork(nasName)
    }

    internal fun disconnectNas() = synchronized(lock) {
        WorkManager.getInstance(context).cancelUniqueWork(nasName)
        nasSettings.delete()
    }

    private fun writeNas(state: NasBackupState, provider: NasArchiveStore): VaultArchiveEntry {
        val entry = ArchiveVault.backupStandardVerified(app, host.syncAdapter(), provider)
        nasSettings.save(state.copy(lastVerifiedMillis = System.currentTimeMillis(),
            message = "Network backup written and read-back verified."))
        return entry
    }

    internal fun backupNasNow(): VaultArchiveEntry = synchronized(lock) {
        val state = requireNotNull(nasSettings.load())
        try { writeNas(state, nasProvider(state.destination)) }
        catch (e: Exception) {
            nasSettings.save(state.copy(message = "Network backup not verified. Check server access, credentials, space and existing archives."))
            throw e
        }
    }

    internal fun runNasAutomatic() = synchronized(lock) {
        val state = nasSettings.load() ?: return@synchronized
        if (!state.due(System.currentTimeMillis())) return@synchronized
        try {
            val provider = nasProvider(state.destination)
            if (!state.belowCap(provider.candidateCount(app))) {
                nasSettings.save(state.copy(message = "Archive safety cap reached. No files deleted."))
                return@synchronized
            }
            writeNas(state, provider)
        } catch (_: Exception) {
            nasSettings.save(state.copy(message = "Automatic network backup not verified. Check NAS connectivity and access."))
            // Do not immediately retry an ambiguous upload.
        }
    }

    internal fun previewNas(entry: VaultArchiveEntry): StandardArchivePreview = synchronized(lock) {
        val state = requireNotNull(nasSettings.load())
        ArchiveVault.previewStandard(app, entry, host.syncAdapter(), nasProvider(state.destination))
    }

    internal fun recoverNas(entry: VaultArchiveEntry, preview: StandardArchivePreview) = synchronized(lock) {
        val state = requireNotNull(nasSettings.load())
        ArchiveVault.recoverPreviewedStandard(app, entry, preview, host.syncAdapter(), nasProvider(state.destination))
    }

    internal fun localStatus(): LocalBackupState = synchronized(lock) { localSettings.load() }

    internal fun selectLocalFolder(uri: android.net.Uri): LocalBackupState = synchronized(lock) {
        val provider = LocalArchiveStore(context, uri)
        provider.candidateCount(app)
        val old = runCatching { localSettings.load() }.getOrDefault(LocalBackupState())
        val state = old.copy(folder = uri.toString(), enabled = false,
            lastVerifiedMillis = if (old.folder == uri.toString()) old.lastVerifiedMillis else 0,
            message = "Folder selected. Automatic backup is off until enabled.")
        localSettings.save(state)
        WorkManager.getInstance(context).cancelUniqueWork(localName)
        state
    }

    private fun localProvider(state: LocalBackupState): LocalArchiveStore {
        require(state.folder.isNotBlank()) { "Choose a backup folder first" }
        return LocalArchiveStore(context, android.net.Uri.parse(state.folder))
    }

    internal fun localArchives(): List<VaultArchiveEntry> = synchronized(lock) {
        ArchiveVault.list(app, localProvider(localSettings.load()))
    }

    internal fun configureLocal(hours: Int, limit: Int): LocalBackupState = synchronized(lock) {
        val old = localSettings.load()
        localProvider(old).candidateCount(app)
        val state = old.copy(enabled = true, intervalHours = hours, archiveLimit = limit,
            message = "Automatic metadata backup enabled.")
        localSettings.save(state)
        // No connectivity constraint: local storage works offline.
        val request = PeriodicWorkRequest.Builder(LocalBackupWorker::class.java, hours.toLong(), TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build()).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(localName, ExistingPeriodicWorkPolicy.UPDATE, request)
        state
    }

    internal fun disableLocal(): LocalBackupState = synchronized(lock) {
        val state = runCatching { localSettings.load() }.getOrDefault(LocalBackupState())
            .copy(enabled = false, message = "Automatic backup disabled. Files retained.")
        localSettings.save(state)
        WorkManager.getInstance(context).cancelUniqueWork(localName)
        state
    }

    internal fun forgetLocal(): LocalBackupState = synchronized(lock) {
        val old = runCatching { localSettings.load() }.getOrDefault(LocalBackupState())
        val state = LocalBackupState(message = "Folder disconnected. Files retained.")
        localSettings.save(state)
        WorkManager.getInstance(context).cancelUniqueWork(localName)
        if (old.folder.isNotBlank()) runCatching {
            context.contentResolver.releasePersistableUriPermission(android.net.Uri.parse(old.folder),
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        state
    }

    private fun writeLocal(state: LocalBackupState, provider: LocalArchiveStore): VaultArchiveEntry {
        val entry = ArchiveVault.backupStandardVerified(app, host.syncAdapter(), provider)
        localSettings.save(state.copy(lastVerifiedMillis = System.currentTimeMillis(),
            message = "Local backup written and read-back verified."))
        return entry
    }

    internal fun backupLocalNow(): VaultArchiveEntry = synchronized(lock) {
        val state = localSettings.load()
        try {
            writeLocal(state, localProvider(state))
        } catch (e: Exception) {
            localSettings.save(state.copy(message = "Local backup not verified. Check folder access, free space and existing files."))
            throw e
        }
    }

    internal fun runLocalAutomatic() = synchronized(lock) {
        val state = localSettings.load()
        if (!state.due(System.currentTimeMillis())) return@synchronized
        try {
            val provider = localProvider(state)
            if (!state.belowCap(provider.candidateCount(app))) {
                localSettings.save(state.copy(message = "Archive safety cap reached. Review the folder; no files were deleted."))
                return@synchronized
            }
            writeLocal(state, provider)
        } catch (_: Exception) {
            localSettings.save(state.copy(message = "Automatic backup not verified. Check folder access, mounted storage and free space."))
            // An interrupted write may have left a file. Do not retry immediately.
        }
    }

    internal fun previewLocal(entry: VaultArchiveEntry): StandardArchivePreview = synchronized(lock) {
        ArchiveVault.previewStandard(app, entry, host.syncAdapter(), localProvider(localSettings.load()))
    }

    internal fun recoverLocal(entry: VaultArchiveEntry, preview: StandardArchivePreview) = synchronized(lock) {
        ArchiveVault.recoverPreviewedStandard(app, entry, preview, host.syncAdapter(), localProvider(localSettings.load()))
    }

    internal fun driveStatus(): DriveBackupState = synchronized(lock) { driveSettings.load() }

    internal fun configureDrive(accountHash: String, hours: Int, limit: Int, wifiOnly: Boolean): DriveBackupState = synchronized(lock) {
        require(accountHash.matches(Regex("[a-f0-9]{64}"))) { "Cannot bind automatic backup to this Google account" }
        val old = driveSettings.load()
        val state = DriveBackupState(accountHash, true, hours, limit, wifiOnly,
            if (old.accountHash == accountHash) old.lastVerifiedMillis else 0,
            "Automatic standard backups enabled on this device.")
        driveSettings.save(state)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build()
        val request = PeriodicWorkRequest.Builder(DriveBackupWorker::class.java, hours.toLong(), TimeUnit.HOURS)
            .setConstraints(constraints)
            .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(driveName, ExistingPeriodicWorkPolicy.UPDATE, request)
        state
    }

    internal fun disableDrive(): DriveBackupState = synchronized(lock) {
        val state = runCatching { driveSettings.load() }.getOrDefault(DriveBackupState())
            .copy(enabled = false, message = "Automatic backups disabled. Existing archives retained.")
        driveSettings.save(state)
        WorkManager.getInstance(context).cancelUniqueWork(driveName)
        state
    }

    /** Background is upload-only, with no UI resolution, tokens or keys saved.
     * Serialize authorization, consent and archive operations so a stale job
     * cannot upload after an account switch or local disable has committed. */
    internal fun runDriveAutomatic() = synchronized(lock) {
        val state = driveSettings.load()
        if (!state.due(System.currentTimeMillis())) return@synchronized
        fun status(message: String) { driveSettings.save(state.copy(message = message)) }
        try {
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(DriveVaultUi.SCOPE))).build()
            val result = Tasks.await(Identity.getAuthorizationClient(context).authorize(request), 30, TimeUnit.SECONDS)
            if (result.hasResolution() || !result.grantedScopes.contains(DriveVaultUi.SCOPE) || result.accessToken.isNullOrBlank()) {
                status("Google needs authorization. Open Drive vault; no backup was uploaded.")
                return@synchronized
            }
            val provider = DriveArchiveStore(requireNotNull(result.accessToken))
            if (!state.matchesAccount(provider.accountIdentity().fingerprint)) {
                status("Google account changed. Review automatic backup settings; no backup was uploaded.")
                return@synchronized
            }
            val entries = ArchiveVault.list(app, provider)
            if (!state.belowCap(entries.size)) {
                status("Archive safety cap reached. Review Drive backups or increase the cap; no files were deleted.")
                return@synchronized
            }
            ArchiveVault.backupStandardVerified(app, host.syncAdapter(), provider)
            driveSettings.save(state.copy(lastVerifiedMillis = System.currentTimeMillis(),
                message = "Automatic backup uploaded and read-back verified."))
        } catch (e: Exception) {
            val transient = e is IOException || e is java.util.concurrent.TimeoutException ||
                e is DriveHttpError && (e.status == 408 || e.status == 429 || e.status in 500..599 && e.status != 507)
            status(when {
                e is DriveHttpError && e.status == 401 -> "Google authorization expired. Open Drive vault."
                e is DriveHttpError && e.status in listOf(403, 507) -> "Drive access or quota prevented backup. No archives were deleted."
                transient -> "Backup not verified. A network interruption may have left an archive; review the list."
                else -> "Automatic backup stopped safely. Open Drive vault to review authorization or compatibility."
            })
            // Do not immediately retry an ambiguous upload: it may have succeeded.
        }
    }

    internal fun previewStandardArchive(entry: VaultArchiveEntry, provider: ArchiveStore): StandardArchivePreview = synchronized(lock) {
        ArchiveVault.previewStandard(app, entry, host.syncAdapter(), provider)
    }

    internal fun recoverPreviewedStandardArchive(entry: VaultArchiveEntry, preview: StandardArchivePreview, provider: ArchiveStore) = synchronized(lock) {
        ArchiveVault.recoverPreviewedStandard(app, entry, preview, host.syncAdapter(), provider)
    }

    internal fun recoverStandardArchive(entry: VaultArchiveEntry, provider: ArchiveStore) = synchronized(lock) {
        ArchiveVault.recoverStandard(app, entry, host.syncAdapter(), provider)
    }

    internal fun backupArchive(recoveryKey: String, provider: ArchiveStore): VaultArchiveEntry = synchronized(lock) {
        val key = SnapshotEnvelope.decodeRecoveryKey(recoveryKey)
        try { ArchiveVault.backup(app, key, host.syncAdapter(), provider) }
        finally { key.fill(0) }
    }

    internal fun recoverArchive(recoveryKey: String, entry: VaultArchiveEntry, provider: ArchiveStore) = synchronized(lock) {
        val key = SnapshotEnvelope.decodeRecoveryKey(recoveryKey)
        try { ArchiveVault.recover(app, key, entry, host.syncAdapter(), provider) }
        finally { key.fill(0) }
    }

    /** Manual backup ignores scheduling constraints, but still rejects conflicts. */
    fun backupNow(): AndroidSyncStatus = backup(false)
    internal fun backup(background: Boolean) = operate(background) { settings, key, adapter, transport ->
        SyncCoordinator.backup(app, key, settings.checkpoint, adapter, transport)
    }

    /** Only call after user approval of the exact latest revision. No Worker
     * invokes this method. The app-specific adapter is responsible for safe merge. */
    fun recover(approvedRevision: Long): AndroidSyncStatus = operate(false) { settings, key, adapter, transport ->
        SyncCoordinator.recover(app, key, settings.checkpoint, approvedRevision, adapter, transport)
    }
}

class SyncWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result = try {
        val status = GoblinSync(applicationContext).backup(true)
        if (status.phase == SyncPhase.RETRY && runAttemptCount < 4) Result.retry()
        else if (status.phase == SyncPhase.ERROR || status.phase == SyncPhase.RETRY) Result.failure()
        else Result.success()
    } catch (_: Exception) { Result.failure() }
}


/** Unique WorkManager periodic job. A background operation never launches
 * authorization UI, restores data or removes an archive. */
class DriveBackupWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result = try {
        GoblinSync(applicationContext).runDriveAutomatic()
        Result.success()
    } catch (_: Exception) { Result.failure() }
}


/** Offline-capable upload-only metadata backup. Never restores or deletes data. */
class LocalBackupWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result = try {
        GoblinSync(applicationContext).runLocalAutomatic()
        Result.success()
    } catch (_: Exception) { Result.failure() }
}


/** Network metadata worker. Never recovers data or deletes remote archives. */
class NasBackupWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result = try {
        GoblinSync(applicationContext).runNasAutomatic()
        Result.success()
    } catch (_: Exception) { Result.failure() }
}
