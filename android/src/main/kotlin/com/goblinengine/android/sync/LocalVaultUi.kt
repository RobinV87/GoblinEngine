package com.goblinengine.android.sync

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import com.goblinengine.sync.VaultArchiveEntry
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.ExecutorService

/** Remains in SyncSettingsActivity: app recovery fences are unchanged. */
internal class LocalVaultUi(
    private val activity: Activity,
    private val sync: GoblinSync,
    private val executor: ExecutorService,
    private val onClosed: () -> Unit,
) {
    companion object { const val REQUEST = 7135 }
    private var active = true
    private var dialog: AlertDialog? = null
    private var state = LocalBackupState()
    private fun alive() = active && !activity.isFinishing && !activity.isDestroyed

    fun open() = reload()

    private fun show(builder: AlertDialog.Builder) {
        if (!alive()) return
        dialog?.dismiss()
        dialog = builder.create().also { it.show() }
    }

    private fun <T> work(message: String, action: () -> T, success: (T) -> Unit) {
        if (!alive()) return
        show(AlertDialog.Builder(activity).setTitle("Local backup").setMessage(message).setCancelable(false))
        executor.execute {
            val result = runCatching { action() }
            activity.runOnUiThread {
                if (!alive()) return@runOnUiThread
                result.fold(success) {
                    show(AlertDialog.Builder(activity).setTitle("Local backup stopped")
                        .setMessage("Check the selected folder, storage space, backup integrity or app compatibility. No existing backup file was intentionally replaced. An interrupted write may have left an incomplete file.")
                        .setPositiveButton("Back") { _, _ -> menu(null) }
                        .setNegativeButton("Close") { _, _ -> close() }.setOnCancelListener { close() })
                }
            }
        }
    }

    private fun reload() = work("Checking saved folder…", {
        val current = sync.localStatus()
        val entries = if (current.folder.isEmpty()) emptyList() else runCatching { sync.localArchives() }.getOrNull()
        current to entries
    }) { (current, entries) ->
        state = current
        menu(entries)
    }

    private fun menu(entries: List<VaultArchiveEntry>?) {
        val selected = state.folder.isNotEmpty()
        val folder = if (selected) "Selected folder · ${if (entries == null) "unavailable or not checked" else "accessible"}" else "No folder selected"
        val verified = if (state.lastVerifiedMillis > 0) DateFormat.getDateTimeInstance().format(Date(state.lastVerifiedMillis)) else "None"
        val summary = "$folder\n${entries?.size?.let { "$it candidate backups" } ?: "Backup list unavailable"}\nLast verified backup on this device: $verified\n" +
            (if (state.enabled) "Automatic: every ${state.intervalHours / 24} day(s) · cap ${state.archiveLimit}" else "Automatic: off") +
            "\n${state.message}\n\nMetadata only, no recovery key or Google account. Files are readable to anyone with folder access. Use a dedicated folder on device, SD card or USB. Your Android document provider may offer remote folders too. Keep a separate copy off-device."
        val labels = mutableListOf("Choose / change backup folder")
        val actions = mutableListOf<() -> Unit>({ pickFolder() })
        fun option(label: String, action: () -> Unit) { labels.add(label); actions.add(action) }
        if (selected && entries != null) {
            option("Back up now") { confirmBackup() }
            option("Recover a backup (${entries.size})") { choose(entries) }
            option("Automatic backup settings") { configure() }
        }
        if (state.enabled) option("Disable automatic backups") {
            work("Disabling scheduled backups…", { sync.disableLocal() }) { reload() }
        }
        if (selected) option("Disconnect folder (keep files)") {
            show(AlertDialog.Builder(activity).setTitle("Disconnect backup folder?")
                .setMessage("Stops scheduled backups and forgets this folder. Existing files are retained.")
                .setPositiveButton("Disconnect") { _, _ -> work("Disconnecting…", { sync.forgetLocal() }) { reload() } }
                .setNegativeButton("Cancel") { _, _ -> reload() })
        }
        option("Refresh folder") { reload() }
        // A scrollable body keeps the dashboard usable on small displays.
        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 8, 24, 8) }
        body.addView(TextView(activity).apply { text = summary; textSize = 15f; setPadding(0, 0, 0, 12) })
        labels.forEachIndexed { index, label ->
            body.addView(android.widget.Button(activity).apply {
                text = label; isAllCaps = false
                setOnClickListener { actions[index]() }
            })
        }
        show(AlertDialog.Builder(activity).setTitle("Local backup")
            .setView(android.widget.ScrollView(activity).apply { addView(body) })
            .setNegativeButton("Close") { _, _ -> close() }.setOnCancelListener { close() })
    }

    private fun pickFolder() {
        try {
            activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            }, REQUEST)
        } catch (_: Exception) {
            show(AlertDialog.Builder(activity).setTitle("Folder picker unavailable")
                .setMessage("Use an Android document provider that supports persistent folder access.")
                .setPositiveButton("Back") { _, _ -> reload() })
        }
    }

    fun onResult(resultCode: Int, data: Intent?) {
        if (!alive()) return
        val uri = data?.data
        if (resultCode != Activity.RESULT_OK || uri == null) { reload(); return }
        val mode = (data?.flags ?: 0) and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        work("Checking persistent folder access…", {
            require(mode == (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
            activity.contentResolver.takePersistableUriPermission(uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            sync.selectLocalFolder(uri)
        }) { reload() }
    }

    private fun confirmBackup() {
        show(AlertDialog.Builder(activity).setTitle("Back up to selected folder?")
            .setMessage("A new standard metadata file will be created and read back for verification. No existing files will be overwritten.")
            .setPositiveButton("Back up") { _, _ ->
                work("Writing and verifying metadata backup…", { sync.backupLocalNow() }) {
                    show(AlertDialog.Builder(activity).setTitle("Verified local backup")
                        .setMessage("Backup saved. No recovery key needed.\nArchive: ${it.archiveId}")
                        .setPositiveButton("Done") { _, _ -> reload() }.setOnCancelListener { reload() })
                }
            }.setNegativeButton("Cancel") { _, _ -> reload() }.setOnCancelListener { reload() })
    }

    private fun configure() {
        val hours = listOf(24, 72, 168)
        val limits = listOf(30, 90, 180)
        val fields = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 8, 24, 8) }
        fun selector(title: String, labels: List<String>, index: Int): Spinner {
            fields.addView(TextView(activity).apply { text = title })
            return Spinner(activity).apply {
                adapter = android.widget.ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, labels)
                setSelection(index.coerceAtLeast(0))
                fields.addView(this)
            }
        }
        val interval = selector("Frequency", listOf("Daily", "Every 3 days", "Weekly"), hours.indexOf(state.intervalHours))
        val cap = selector("Automatic archive safety cap", limits.map { it.toString() }, limits.indexOf(state.archiveLimit))
        show(AlertDialog.Builder(activity).setTitle("Automatic local backups")
            .setMessage("Enable periodic standard metadata backups to this folder. No network is required for local storage. Android can delay jobs; removable storage must be mounted. At the cap, automatic backups stop without deleting any files.")
            .setView(fields).setPositiveButton("Enable / save") { _, _ ->
                val selectedHours = hours[interval.selectedItemPosition]
                val selectedCap = limits[cap.selectedItemPosition]
                work("Saving preferences…", { sync.configureLocal(selectedHours, selectedCap) }) { reload() }
            }.setNegativeButton("Cancel") { _, _ -> reload() }.setOnCancelListener { reload() })
    }

    private fun choose(entries: List<VaultArchiveEntry>) {
        if (entries.isEmpty()) {
            show(AlertDialog.Builder(activity).setTitle("No backups in this folder")
                .setMessage("Choose the folder containing this app's .gsvplain metadata backups. Full library ZIPs use the app's separate import action.")
                .setPositiveButton("Back") { _, _ -> reload() })
            return
        }
        val labels = entries.map {
            (if (it.createdMillis > 0) DateFormat.getDateTimeInstance().format(Date(it.createdMillis)) else "Date unavailable") +
                " · " + String.format(java.util.Locale.US, "%.2f MiB", it.encryptedBytes / 1048576.0) + "\n" + it.archiveId
        }.toTypedArray()
        show(AlertDialog.Builder(activity).setTitle("Select exact backup")
            .setItems(labels) { _, i ->
                val entry = entries[i]
                work("Validating selected backup…", { sync.previewLocal(entry) }) { preview ->
                    val builder = AlertDialog.Builder(activity).setTitle(if (preview.canRestore) "Review recovery" else "Recovery blocked")
                        .setMessage(preview.description + "\n\nArchive: ${entry.archiveId}")
                        .setNegativeButton("Back") { _, _ -> choose(entries) }.setOnCancelListener { choose(entries) }
                    if (preview.canRestore) builder.setPositiveButton("Recover") { _, _ ->
                        work("Rechecking and recovering selected backup…", { sync.recoverLocal(entry, preview) }) {
                            show(AlertDialog.Builder(activity).setTitle("Recovery completed")
                                .setMessage("Reopen the app to reload its data.")
                                .setPositiveButton("Done") { _, _ -> close() }.setOnCancelListener { close() })
                        }
                    }
                    show(builder)
                }
            }.setNegativeButton("Back") { _, _ -> reload() }.setOnCancelListener { reload() })
    }

    fun close() { destroy(); if (!activity.isFinishing && !activity.isDestroyed) onClosed() }
    fun destroy() { active = false; dialog?.dismiss(); dialog = null }
}
