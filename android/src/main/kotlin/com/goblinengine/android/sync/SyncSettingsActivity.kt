package com.goblinengine.android.sync

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.goblinengine.sync.SyncPhase
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

/** Consumer launches GoblinSync.settingsIntent(context). The Application must
 * implement GoblinSyncHost. Credentials are never placed in Intent extras. */
class SyncSettingsActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var root: LinearLayout
    private var running = false
    private lateinit var sync: GoblinSync
    private var drive: DriveVaultUi? = null
    private var local: LocalVaultUi? = null
    private var nas: NasVaultUi? = null
    private var nasState: NasBackupState? = null
    private var localState: LocalBackupState? = null
    private var driveState: DriveBackupState? = null

    private fun openNas() {
        if (running) return
        running = true
        nas = NasVaultUi(this, sync, executor) {
            nas = null
            running = false
            runTask { sync.status() }
        }.also { it.open() }
    }

    private fun openLocal() {
        if (running) return
        running = true
        local = LocalVaultUi(this, sync, executor) {
            local = null
            running = false
            runTask { sync.status() }
        }.also { it.open() }
    }

    private fun openDrive() {
        if (running) return
        running = true
        drive = DriveVaultUi(this, sync, executor) {
            drive = null
            running = false
            runTask { sync.status() }
        }.also { it.open() }
    }

    @Deprecated("Activity result callback for Google authorization")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == DriveVaultUi.REQUEST) drive?.onResult(resultCode, data)
        if (requestCode == LocalVaultUi.REQUEST) local?.onResult(resultCode, data)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        title = "GoblinSync"
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        setContentView(ScrollView(this).apply { addView(root) })
        try { sync = GoblinSync(this) }
        catch (_: Exception) { text("This app has not connected its GoblinSync adapter yet."); return }
        runTask { sync.status() }
    }

    private fun text(value: String, size: Float = 16f) {
        root.addView(TextView(this).apply {
            text = value
            textSize = size
            setPadding(0, 8, 0, 8)
        })
    }

    private fun action(label: String, enabled: Boolean = true, run: () -> Unit) {
        root.addView(Button(this).apply {
            text = label
            isAllCaps = false
            isEnabled = enabled && !running
            setOnClickListener { if (!running) run() }
        })
    }

    private fun runTask(work: () -> AndroidSyncStatus) {
        if (running) return
        running = true
        root.removeAllViews()
        text("GoblinSync", 24f)
        text("Working… Keep this screen open for the result.")
        executor.execute {
            val result = runCatching { work() }
            val localDriveState = runCatching { sync.driveStatus() }.getOrNull()
            val folderState = runCatching { sync.localStatus() }.getOrNull()
            val networkState = runCatching { sync.nasStatus() }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                running = false
                driveState = localDriveState
                localState = folderState
                nasState = networkState
                result.fold(::render) {
                    root.removeAllViews()
                    text("Could not complete the operation. Your local app data was not intentionally replaced.")
                    text("If the local key cannot be unlocked, disconnect and reconnect using your offline recovery key.")
                    action("Local backup") { openLocal() }
                    action("NAS backup") { openNas() }
                    action("Disable automatic local backups") { runTask { sync.disableLocal(); sync.status() } }
                    action("Google Drive vault (experimental)") { openDrive() }
                    action("Disable automatic Drive backups") { confirmDisableDrive() }
                    action("Refresh") { runTask { sync.status() } }
                    action("Disconnect local vault") { confirmDisconnect() }
                }
            }
        }
    }

    private fun render(state: AndroidSyncStatus) {
        root.removeAllViews()
        text("GoblinSync", 26f)
        text("Your storage. Your data.")
        text("Local storage", 20f)
        action("Local backup") { openLocal() }
        text("Choose a device, SD card or USB folder for verified metadata backups. No Google account, network or recovery code required for local storage.", 14f)
        localState?.let { state ->
            text(if (state.enabled) "Automatic local backups enabled" else "Automatic local backups off", 15f)
            if (state.lastVerifiedMillis > 0) text("Last verified local backup: " + DateFormat.getDateTimeInstance().format(Date(state.lastVerifiedMillis)), 14f)
            if (state.message.isNotBlank()) text(state.message, 14f)
        }
        if (localState?.enabled != false) action("Disable automatic local backups") { runTask { sync.disableLocal(); sync.status() } }
        text("Network storage / NAS", 20f)
        action("NAS backup") { openNas() }
        text("SMB 2/3 (signed, trusted LAN or VPN) and HTTPS WebDAV. Standard metadata backups need no recovery key or Google account.", 14f)
        nasState?.let { state ->
            text(if (state.enabled) "Automatic NAS backups enabled" else "Automatic NAS backups off", 15f)
            if (state.lastVerifiedMillis > 0) text("Last verified NAS backup: " + DateFormat.getDateTimeInstance().format(Date(state.lastVerifiedMillis)), 14f)
            if (state.message.isNotBlank()) text(state.message, 14f)
        }
        if (nasState?.enabled == true) action("Disable automatic NAS backups") { runTask { sync.disableNas(); sync.status() } }
        text("Google Drive", 20f)
        action("Google Drive vault (experimental)") { openDrive() }
        text("Manual or opt-in periodic backups to Google Drive. Standard mode needs no recovery key; encrypted manual backups are optional. No server required.")
        driveState?.let { state ->
            text(if (state.enabled) "Automatic Drive backups enabled on this device" else "Automatic Drive backups off", 15f)
            if (state.lastVerifiedMillis > 0) text("Last verified Drive upload on this device: " + DateFormat.getDateTimeInstance().format(Date(state.lastVerifiedMillis)), 14f)
            if (state.message.isNotBlank()) text(state.message, 14f)
        }
        if (driveState?.enabled != false) action("Disable automatic Drive backups") { confirmDisableDrive() }
        text("Self-hosted vault", 20f)
        if (!state.configured) {
            text("Not connected. Automatic backups are disabled.")
            action("Connect to your vault") { connectDialog() }
            return
        }
        text(when (state.phase) {
            SyncPhase.NEVER -> "Connected · no successful backup yet"
            SyncPhase.UP_TO_DATE -> "Last backup matches the checked snapshot"
            SyncPhase.BACKED_UP -> "Backup completed"
            SyncPhase.REMOTE_CHANGED -> "Remote changes found · review before recovering"
            SyncPhase.RECOVERED -> "Recovery completed"
            SyncPhase.RETRY -> "Temporary failure · retry eligible"
            SyncPhase.ERROR -> "Sync stopped safely"
        }, 19f)
        text("Local checkpoint: ${state.revision}  |  Last seen remote: ${state.remoteRevision}")
        if (state.lastSuccessMillis > 0) text("Last successful operation: " +
            DateFormat.getDateTimeInstance().format(Date(state.lastSuccessMillis)))
        if (state.message.isNotBlank()) text(state.message)
        action("Back up now") { runTask { sync.backupNow() } }
        action("Check server") { runTask { sync.checkRemote() } }
        action("Recover latest snapshot", state.remoteRevision > 0 && state.remoteRevision >= state.revision) {
            AlertDialog.Builder(this).setTitle("Recover revision ${state.remoteRevision}?")
                .setMessage("The app adapter will validate and merge the selected snapshot. Local data must be preserved or the operation rejected. Background sync never restores automatically.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Recover") { _, _ -> runTask { sync.recover(state.remoteRevision) } }.show()
        }
        text("Automatic backup", 20f)
        val options = state.options
        fun option(label: String, checked: Boolean): CheckBox = CheckBox(this).apply {
            text = label; isChecked = checked; root.addView(this)
        }
        val automatic = option("Enable periodic backup", options.automatic)
        val unmetered = option("Unmetered networks only (usually Wi-Fi)", options.unmeteredOnly)
        val charging = option("Only while charging", options.chargingOnly)
        val launch = option("Queue backup on app launch", options.onLaunch)
        val interval = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine()
            setText(options.intervalHours.toString())
            hint = "Interval in hours (1–24)"
            contentDescription = "Backup interval in hours"
        }
        text("Interval in hours (1–24; Android may delay work)")
        root.addView(interval)
        action("Save backup preferences") {
            val hours = interval.text.toString().toIntOrNull()
            if (hours == null || hours !in 1..24) {
                interval.error = "Enter 1–24 hours"; return@action
            }
            val selected = SyncOptions(automatic.isChecked, unmetered.isChecked, charging.isChecked, launch.isChecked, hours)
            runTask { sync.configure(selected) }
        }
        text("Only consistent snapshots up to 32 MiB are supported. Keep an offline copy of your recovery key and access token.")
        action("Disconnect local vault") { confirmDisconnect() }
    }

    private fun confirmDisableDrive() {
        AlertDialog.Builder(this).setTitle("Disable automatic Drive backups?")
            .setMessage("Stop future automatic uploads on this device. Existing archives and app data remain. An already-running upload may finish.")
            .setNegativeButton("Cancel", null).setPositiveButton("Disable") { _, _ ->
                runTask { sync.disableDrive(); sync.status() }
            }.show()
    }

    private fun connectDialog() {
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 8)
        }
        fun field(label: String, secret: Boolean): EditText = EditText(this).apply {
            hint = label
            contentDescription = label
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or (if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_URI)
            if (secret) {
                isSaveEnabled = false
                importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
                imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            }
            fields.addView(this)
        }
        val endpoint = field("https://your-server", false)
        val token = field("Vault access token", true)
        val recovery = field("Recovery key", true)
        val dialog = AlertDialog.Builder(this).setTitle("Connect to GoblinSync")
            .setMessage("Use the existing vault credentials. Keep a separate offline recovery copy. Connecting does not upload or restore data.")
            .setView(fields).setNegativeButton("Cancel", null)
            .setPositiveButton("Connect", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val url = endpoint.text.toString().trim()
                val access = token.text.toString().trim()
                val key = recovery.text.toString().trim()
                if (url.isBlank() || access.isBlank() || key.isBlank()) {
                    recovery.error = "All three fields are required"; return@setOnClickListener
                }
                token.text.clear(); recovery.text.clear()
                dialog.dismiss()
                runTask { sync.connect(url, access, key) }
            }
        }
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
    }

    private fun confirmDisconnect() {
        AlertDialog.Builder(this).setTitle("Disconnect this app?")
            .setMessage("This removes local vault credentials and the sync checkpoint. Server history and app data remain. You need your offline recovery key and access token to reconnect.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Disconnect") { _, _ -> runTask { sync.disconnect(); sync.status() } }.show()
    }

    override fun onDestroy() {
        // Do not interrupt an in-flight app merge; it must finish or roll back.
        nas?.destroy()
        nas = null
        local?.destroy()
        local = null
        drive?.destroy()
        drive = null
        executor.shutdown()
        super.onDestroy()
    }
}
