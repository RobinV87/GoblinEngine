package com.goblinengine.android.sync

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.goblinengine.sync.ArchiveProtection
import com.goblinengine.sync.SnapshotEnvelope
import com.goblinengine.sync.VaultArchiveEntry
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.Scope
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.ExecutorService

/** Remains inside SyncSettingsActivity so consumer recovery fences continue
 * to recognise the only permitted recovery screen. No saved tokens or keys. */
internal class DriveVaultUi(
    private val activity: Activity,
    private val sync: GoblinSync,
    private val executor: ExecutorService,
    private val onClosed: () -> Unit,
) {
    companion object {
        const val REQUEST = 7134
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"
    }

    private var active = false
    private var dialog: AlertDialog? = null
    private var provider: DriveArchiveStore? = null
    private var account = ""
    private var accountHash = ""
    private var settings = DriveBackupState()

    private fun alive() = active && !activity.isFinishing && !activity.isDestroyed

    fun open() {
        if (active) return
        active = true
        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(activity) != 0) {
            fail("Google Play services are unavailable. The self-hosted vault still works.")
            return
        }
        try {
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(SCOPE))).build()
            Identity.getAuthorizationClient(activity).authorize(request)
                .addOnSuccessListener(activity) { result ->
                    if (!alive()) return@addOnSuccessListener
                    if (result.hasResolution()) {
                        try {
                            activity.startIntentSenderForResult(
                                requireNotNull(result.pendingIntent).intentSender,
                                REQUEST, null, 0, 0, 0)
                        } catch (_: Exception) { fail("Could not open Google authorization.") }
                    } else authorised(result)
                }.addOnFailureListener(activity) {
                    fail("Google Drive authorization failed. Check the app's registered OAuth package and signing certificate.")
                }
        } catch (_: Exception) { fail("Google Drive authorization is unavailable.") }
    }

    fun onResult(resultCode: Int, data: Intent?) {
        if (!alive()) return
        if (resultCode != Activity.RESULT_OK || data == null) { close(); return }
        try {
            authorised(Identity.getAuthorizationClient(activity).getAuthorizationResultFromIntent(data))
        } catch (_: Exception) { fail("Google Drive authorization was not completed.") }
    }

    private fun authorised(result: AuthorizationResult) {
        try {
            require(result.grantedScopes.contains(SCOPE))
            val store = DriveArchiveStore(requireNotNull(result.accessToken))
            provider = store
            work("Checking Google Drive…", {
                Triple(store.accountIdentity(), sync.listArchives(store), sync.driveStatus())
            }) { (identity, entries, state) ->
                account = identity.label
                accountHash = identity.fingerprint
                settings = state
                menu(entries)
            }
        } catch (_: Exception) { fail("Google did not grant the required file access.") }
    }

    private fun show(builder: AlertDialog.Builder) {
        if (!alive()) return
        dialog?.dismiss()
        dialog = builder.create().also { d ->
            d.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            d.show()
            d.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun <T> work(message: String, action: () -> T, success: (T) -> Unit) {
        if (!alive()) return
        show(AlertDialog.Builder(activity).setTitle("Google Drive vault").setMessage(message).setCancelable(false))
        executor.execute {
            val result = runCatching { action() }
            activity.runOnUiThread {
                if (!alive()) return@runOnUiThread
                dialog?.dismiss()
                result.fold(success) { e ->
                    fail(when {
                        e is DriveHttpError && e.status == 401 -> "Google authorization expired. Reopen Drive vault to authorize again."
                        e is DriveHttpError && e.status == 403 -> "Google Drive refused access or the account has insufficient storage."
                        e is javax.crypto.AEADBadTagException -> "Wrong recovery key or altered archive. No unauthenticated data was restored."
                        e is java.io.IOException -> "Connection interrupted. Refresh the archive list before retrying; an upload may have completed."
                        else -> "Operation stopped. Check the archive and app compatibility. Encrypted archives also require the correct recovery key. Refresh before retrying."
                    })
                }
            }
        }
    }

    private fun menu(entries: List<VaultArchiveEntry>) {
        val same = accountHash.isNotBlank() && settings.accountHash == accountHash
        val latest = entries.firstOrNull { it.protection == ArchiveProtection.STANDARD }
        val visible = latest?.let { DateFormat.getDateTimeInstance().format(Date(it.createdMillis)) } ?: "None"
        val verified = if (same && settings.lastVerifiedMillis > 0)
            DateFormat.getDateTimeInstance().format(Date(settings.lastVerifiedMillis)) else "None recorded on this device for this account"
        val automatic = when {
            settings.enabled && same -> "Every ${settings.intervalHours / 24} day(s) · cap ${settings.archiveLimit} archives"
            settings.enabled -> "Enabled for another account; review settings"
            else -> "Off"
        }
        show(AlertDialog.Builder(activity).setTitle("Google Drive vault")
            .setMessage("Account: $account\n\n${entries.size} backups · Latest standard archive: $visible\nLast verified upload on this device: $verified\nAutomatic backup: $automatic" +
                (if (same && settings.message.isNotBlank()) "\n${settings.message}" else "") +
                "\n\nStandard backups need no recovery key. Anyone with file access can read their contents. Encrypted backups remain optional. No archives are automatically deleted.")
            .setPositiveButton("Back up") { _, _ -> standardBackup(entries) }
            .setNeutralButton("More") { _, _ -> options(entries) }
            .setNegativeButton("Close") { _, _ -> close() }
            .setOnCancelListener { close() })
    }

    private fun options(entries: List<VaultArchiveEntry>) {
        show(AlertDialog.Builder(activity).setTitle("Vault actions")
            .setItems(arrayOf("Recover a backup", "Automatic backup settings", "Create encrypted backup")) { _, which ->
                when (which) {
                    0 -> choose(entries)
                    1 -> automaticSettings(entries)
                    else -> keyDialog(null)
                }
            }.setNegativeButton("Back") { _, _ -> menu(entries) }.setOnCancelListener { close() })
    }

    private fun automaticSettings(entries: List<VaultArchiveEntry>) {
        val fields = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 8, 32, 8) }
        val same = accountHash.isNotBlank() && settings.accountHash == accountHash
        fun selector(title: String, choices: List<String>, index: Int): android.widget.Spinner {
            fields.addView(TextView(activity).apply { text = title })
            return android.widget.Spinner(activity).apply {
                adapter = android.widget.ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, choices)
                setSelection(index.coerceAtLeast(0))
                fields.addView(this)
            }
        }
        val hours = listOf(24, 72, 168)
        val limits = listOf(30, 90, 180)
        val interval = selector("Backup frequency", listOf("Daily", "Every 3 days", "Weekly"), hours.indexOf(settings.intervalHours))
        val cap = selector("Safety cap (all accessible app archives)", limits.map { it.toString() }, limits.indexOf(settings.archiveLimit))
        val wifi = android.widget.CheckBox(activity).apply {
            text = "Unmetered networks only (usually Wi-Fi)"
            isChecked = settings.wifiOnly
            fields.addView(this)
        }
        val builder = AlertDialog.Builder(activity).setTitle("Automatic standard backups")
            .setMessage("Account: $account\n\nEnable uploads to this account without a recovery key. Google and anyone with access can read the snapshots. Android may delay work; if Google requires consent or switches accounts, uploads stop safely. At the cap, automatic uploads stop; review files in Drive. No archive is deleted." +
                (if (settings.enabled && !same) "\nSaving will replace this device's previous automatic backup account." else ""))
            .setView(fields).setNegativeButton("Cancel") { _, _ -> menu(entries) }
            .setPositiveButton("Enable / save") { _, _ ->
                if (accountHash.isBlank()) { fail("Google did not provide a stable account identifier. Manual backup remains available."); return@setPositiveButton }
                val selectedHours = hours[interval.selectedItemPosition]
                val selectedLimit = limits[cap.selectedItemPosition]
                val selectedWifi = wifi.isChecked
                work("Saving automatic backup preferences…", {
                    sync.configureDrive(accountHash, selectedHours, selectedLimit, selectedWifi)
                }) { state -> settings = state; menu(entries) }
            }.setOnCancelListener { menu(entries) }
        if (settings.enabled) builder.setNeutralButton("Disable") { _, _ ->
            work("Disabling automatic backup…", { sync.disableDrive() }) { state ->
                settings = state; menu(entries)
            }
        }
        show(builder)
    }

    private fun standardBackup(entries: List<VaultArchiveEntry>) {
        val store = provider ?: return close()
        // Explicit disclosure before the first or any subsequent standard upload.
        // Never silently downgrade an existing encrypted archive.
        show(AlertDialog.Builder(activity).setTitle("Back up to Google Drive?")
            .setMessage("Account: $account\n\nNo recovery key needed. The backup may contain your reading history, annotations, notes and library data. Google Drive protects the file with its own access controls, but GoblinSync will not encrypt its contents.")
            .setPositiveButton("Back up") { _, _ ->
                work("Uploading and verifying backup…", { sync.backupDriveNow(store, accountHash) }) { uploaded ->
                    completed("Backup saved and read-back verified. No recovery key needed. Archive: ${uploaded.archiveId}")
                }
            }.setNegativeButton("Cancel") { _, _ -> menu(entries) }.setOnCancelListener { menu(entries) })
    }

    private fun standardRecovery(entry: VaultArchiveEntry, entries: List<VaultArchiveEntry>) {
        val store = provider ?: return close()
        work("Checking archive and preparing recovery preview…", { sync.previewStandardArchive(entry, store) }) { preview ->
            val builder = AlertDialog.Builder(activity).setTitle(if (preview.canRestore) "Review recovery" else "Recovery blocked")
                .setMessage("Account: $account\nArchive: ${entry.archiveId}\n\n${preview.description}\n\nStandard backup, no key needed. Recovery rechecks the exact previewed content and validates the merge again.")
                .setNegativeButton("Back") { _, _ -> choose(entries) }.setOnCancelListener { choose(entries) }
            if (preview.canRestore) builder.setPositiveButton("Recover") { _, _ ->
                work("Checking and recovering backup…", { sync.recoverPreviewedStandardArchive(entry, preview, store) }) {
                    completed("Recovery completed. Reopen the app to reload its data.")
                }
            }
            show(builder)
        }
    }

    private fun choose(entries: List<VaultArchiveEntry>) {
        if (entries.isEmpty()) {
            show(AlertDialog.Builder(activity).setTitle("No accessible archives")
                .setMessage("No snapshots for this app were found. Check that you authorized the same Google account and OAuth project used for backup.")
                .setPositiveButton("Back") { _, _ -> menu(entries) }.setOnCancelListener { close() })
            return
        }
        val labels = entries.map {
            DateFormat.getDateTimeInstance().format(Date(it.createdMillis)) + " · " +
                String.format(java.util.Locale.US, "%.2f MiB", it.encryptedBytes / 1048576.0) + "\n" +
                (if (it.protection == ArchiveProtection.ENCRYPTED) "Encrypted · key required" else "Standard · no key") + " · " + it.archiveId.take(8)
        }.toTypedArray()
        show(AlertDialog.Builder(activity).setTitle("Select exact archive")
            .setItems(labels) { _, i ->
                val entry = entries[i]
                if (entry.protection == ArchiveProtection.STANDARD) standardRecovery(entry, entries) else keyDialog(entry)
            }
            .setNegativeButton("Back") { _, _ -> menu(entries) }.setOnCancelListener { close() })
    }

    private fun keyDialog(entry: VaultArchiveEntry?) {
        val store = provider ?: return close()
        val fields = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 8, 32, 8) }
        fun secret(hintText: String) = EditText(activity).apply {
            hint = hintText; contentDescription = hintText; setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            fields.addView(this)
        }
        val key = secret("43-character recovery key")
        val confirm = if (entry == null) secret("Confirm recovery key") else null
        if (entry == null) fields.addView(TextView(activity).apply {
            text = "Keep the key offline. Google cannot recover it for you."
        })
        val builder = AlertDialog.Builder(activity)
            .setTitle(if (entry == null) "Encrypt a new archive" else "Recover selected archive?")
            .setMessage(if (entry == null) "Account: $account. Use your existing recovery key, or generate a new one and record it offline. Each backup is independently encrypted."
                else "Account: $account\nArchive: ${entry.archiveId}\nThe app will validate and merge the selected snapshot, or reject it. This is not an automatic overwrite.")
            .setView(fields).setPositiveButton(if (entry == null) "Upload" else "Recover", null)
            .setNegativeButton("Cancel") { _, _ -> close() }.setOnCancelListener { close() }
        if (entry == null) builder.setNeutralButton("Generate key", null)
        show(builder)
        val current = dialog ?: return
        if (entry == null) current.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val generated = SnapshotEnvelope.generateRecoveryKey()
            key.setText(generated)
            confirm?.setText("")
            // The field stays on this secure screen, not clipboard or saved state.
            key.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            key.setTextIsSelectable(true)
            key.error = "Record this key offline, then enter it again below."
        }
        current.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = key.text.toString().trim()
            val valid = runCatching { SnapshotEnvelope.decodeRecoveryKey(value).fill(0) }.isSuccess
            if (!valid || confirm != null && confirm.text.toString().trim() != value) {
                key.error = "Enter a valid recovery key and confirm it for backup."
                return@setOnClickListener
            }
            key.text.clear(); confirm?.text?.clear()
            if (entry == null) work("Encrypting and uploading snapshot…", {
                sync.backupArchive(value, store)
            }) { uploaded -> completed("Encrypted backup saved. Archive: ${uploaded.archiveId}") }
            else work("Authenticating and recovering selected snapshot…", {
                sync.recoverArchive(value, entry, store)
            }) { completed("Recovery completed. Reopen the app to reload its data.") }
        }
    }

    private fun completed(message: String) {
        show(AlertDialog.Builder(activity).setTitle("Google Drive vault").setMessage(message)
            .setPositiveButton("Done") { _, _ -> close() }.setOnCancelListener { close() })
    }

    private fun fail(message: String) {
        if (!alive()) return
        show(AlertDialog.Builder(activity).setTitle("Google Drive vault").setMessage(message)
            .setPositiveButton("Close") { _, _ -> close() }.setOnCancelListener { close() })
    }

    fun close() {
        active = false
        provider = null
        account = ""
        accountHash = ""
        dialog?.dismiss()
        dialog = null
        if (!activity.isDestroyed && !activity.isFinishing) onClosed()
    }

    fun destroy() {
        active = false
        provider = null
        account = ""
        accountHash = ""
        dialog?.dismiss()
        dialog = null
    }
}
