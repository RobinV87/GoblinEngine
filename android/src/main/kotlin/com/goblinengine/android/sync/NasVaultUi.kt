package com.goblinengine.android.sync

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.view.View
import android.widget.*
import com.goblinengine.sync.VaultArchiveEntry
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.ExecutorService

/** Separate NAS connection; never borrows a library server's credentials. */
internal class NasVaultUi(
    private val activity: Activity,
    private val sync: GoblinSync,
    private val executor: ExecutorService,
    private val onClosed: () -> Unit,
) {
    private var active = true
    private var dialog: AlertDialog? = null
    private var state: NasBackupState? = null
    private fun alive() = active && !activity.isFinishing && !activity.isDestroyed
    fun open() = reload()

    private fun show(builder: AlertDialog.Builder) {
        if (!alive()) return
        dialog?.dismiss()
        dialog = builder.create().also { it.show() }
    }

    private fun <T> work(message: String, action: () -> T, success: (T) -> Unit) {
        if (!alive()) return
        show(AlertDialog.Builder(activity).setTitle("NAS backup").setMessage(message).setCancelable(false))
        executor.execute {
            val result = runCatching { action() }
            activity.runOnUiThread {
                if (!alive()) return@runOnUiThread
                result.fold(success) {
                    show(AlertDialog.Builder(activity).setTitle("NAS operation stopped")
                        .setMessage("Check the network, configured directory, account permissions, available space, TLS certificate or SMB signing. A failed write may have left an incomplete file. No existing archive was intentionally replaced. Credentials are not shown in errors.")
                        .setPositiveButton("Back") { _, _ -> menu(null) }
                        .setNegativeButton("Close") { _, _ -> close() }.setOnCancelListener { close() })
                }
            }
        }
    }

    private fun reload() = work("Checking saved network destination…", {
        val current = sync.nasStatus()
        current to if (current == null) emptyList() else runCatching { sync.nasArchives() }.getOrNull()
    }) { (current, entries) ->
        state = current
        menu(entries)
    }

    private fun menu(entries: List<VaultArchiveEntry>?) {
        val current = state
        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 8, 24, 8) }
        fun info(value: String) { body.addView(TextView(activity).apply { text = value; textSize = 15f; setPadding(0, 0, 0, 12) }) }
        fun option(label: String, action: () -> Unit) { body.addView(Button(activity).apply {
            text = label; isAllCaps = false; setOnClickListener { action() }
        }) }
        info("SMB 2/3 or HTTPS WebDAV · standard metadata archives\nNo recovery key, Google account or GoblinSync server required. Archives are readable to anyone with access. Use a dedicated backup folder and account. SMB signing is not encryption; use a trusted LAN or VPN, never expose SMB to the public internet.")
        if (current == null) info("No destination loaded.") else {
            info((if (current.destination.protocol == NasProtocol.SMB) "SMB" else "HTTPS WebDAV") +
                " · " + (if (entries == null) "Server unavailable or not checked" else "${entries.size} candidate backups") +
                "\nLast verified backup on this device: " +
                (if (current.lastVerifiedMillis > 0) DateFormat.getDateTimeInstance().format(Date(current.lastVerifiedMillis)) else "None") +
                "\n" + (if (current.enabled) "Automatic: every ${current.intervalHours / 24} day(s) · cap ${current.archiveLimit}" else "Automatic: off") +
                "\n" + current.message)
        }
        option("Connect / change destination") { connect() }
        if (current != null) {
            option("Test connection (read-only)") {
                work("Testing directory listing…", { sync.testNas(current.destination) }) { count ->
                    show(AlertDialog.Builder(activity).setTitle("Connection verified")
                        .setMessage("Directory listing succeeded. $count recognizable archives. A manual backup is needed to verify write access.")
                        .setPositiveButton("Done") { _, _ -> reload() }.setOnCancelListener { reload() })
                }
            }
            if (entries != null) {
                option("Back up now") {
                    show(AlertDialog.Builder(activity).setTitle("Create NAS backup?")
                        .setMessage("Create a new standard metadata file and verify its contents by reading it back. Existing backups will not be overwritten.")
                        .setPositiveButton("Back up") { _, _ ->
                            work("Writing and verifying NAS archive…", { sync.backupNasNow() }) {
                                show(AlertDialog.Builder(activity).setTitle("Verified NAS backup")
                                    .setMessage("Archive: ${it.archiveId}\nNo recovery key needed.")
                                    .setPositiveButton("Done") { _, _ -> reload() }.setOnCancelListener { reload() })
                            }
                        }.setNegativeButton("Cancel") { _, _ -> reload() }.setOnCancelListener { reload() })
                }
                option("Recover a backup (${entries.size})") { choose(entries) }
                option("Automatic backup settings") { configure(current) }
            }
            if (current.enabled) option("Disable automatic backups") {
                work("Disabling scheduled backups…", { sync.disableNas() }) { reload() }
            }
        }
        option("Disconnect NAS (keep files)") {
            show(AlertDialog.Builder(activity).setTitle("Disconnect NAS?")
                .setMessage("Remove saved NAS credentials and stop future scheduled backups. Existing files are retained.")
                .setPositiveButton("Disconnect") { _, _ -> work("Disconnecting…", { sync.disconnectNas() }) { reload() } }
                .setNegativeButton("Cancel") { _, _ -> reload() }.setOnCancelListener { reload() })
        }
        option("Refresh") { reload() }
        show(AlertDialog.Builder(activity).setTitle("NAS backup")
            .setView(ScrollView(activity).apply { addView(body) })
            .setNegativeButton("Close") { _, _ -> close() }.setOnCancelListener { close() })
    }

    private fun connect() {
        val fields = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 8, 24, 8) }
        val protocol = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, listOf("SMB 2/3", "HTTPS WebDAV"))
            fields.addView(this)
        }
        fun field(hintText: String, secret: Boolean = false): EditText = EditText(activity).apply {
            hint = hintText; contentDescription = hintText; setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or (if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_NORMAL)
            // Disable instance-state/autofill saving for connection fields.
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            if (secret) imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            fields.addView(this)
        }
        val endpoint = field("NAS hostname or IPv4 address")
        val directory = field("Existing share/folder")
        val domain = field("Domain (optional)")
        val user = field("Username")
        val password = field("Password / WebDAV app password", true)
        val current = state?.destination
        if (current != null) {
            endpoint.setText(current.endpoint)
            directory.setText(current.directory)
            domain.setText(current.domain)
            user.setText(current.username)
        }
        protocol.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val smb = position == 0
                endpoint.hint = if (smb) "NAS hostname or IPv4 address" else "https://server.example/backup/"
                directory.visibility = if (smb) View.VISIBLE else View.GONE
                domain.visibility = if (smb) View.VISIBLE else View.GONE
            }
        }
        protocol.setSelection(if (current?.protocol == NasProtocol.WEBDAV) 1 else 0)
        if (!alive()) return
        dialog?.dismiss()
        val editor = AlertDialog.Builder(activity).setTitle("Network destination")
            .setMessage("Use an existing directory. Saving tests read access and stores credentials with Android Keystore encryption. Automatic uploads remain off until enabled. WebDAV requires a trusted HTTPS certificate.")
            .setView(ScrollView(activity).apply { addView(fields) })
            .setPositiveButton("Test and save", null)
            .setNegativeButton("Cancel") { _, _ -> password.text.clear(); reload() }.setOnCancelListener { password.text.clear(); reload() }.create()
        dialog = editor
        editor.show()
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val smb = protocol.selectedItemPosition == 0
            val destination = runCatching {
                NasDestination(if (smb) NasProtocol.SMB else NasProtocol.WEBDAV,
                    endpoint.text.toString().trim(), if (smb) directory.text.toString().trim().trim('/') else "",
                    user.text.toString().trim(), password.text.toString(), if (smb) domain.text.toString().trim() else "")
            }.getOrElse {
                endpoint.error = "Check address, directory and username. HTTPS URL must end in /."
                return@setOnClickListener
            }
            password.text.clear()
            work("Testing and saving NAS connection…", { sync.connectNas(destination) }) { reload() }
        }
    }

    private fun configure(current: NasBackupState) {
        val hours = listOf(24, 72, 168)
        val caps = listOf(30, 90, 180)
        val fields = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 8, 24, 8) }
        fun selector(title: String, choices: List<String>, index: Int): Spinner {
            fields.addView(TextView(activity).apply { text = title })
            return Spinner(activity).apply {
                adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, choices)
                setSelection(index.coerceAtLeast(0)); fields.addView(this)
            }
        }
        val interval = selector("Frequency", listOf("Daily", "Every 3 days", "Weekly"), hours.indexOf(current.intervalHours))
        val cap = selector("Automatic archive safety cap", caps.map { it.toString() }, caps.indexOf(current.archiveLimit))
        val wifi = CheckBox(activity).apply { text = "Unmetered networks only"; isChecked = current.unmeteredOnly; fields.addView(this) }
        show(AlertDialog.Builder(activity).setTitle("Automatic NAS backups")
            .setMessage("Enable periodic metadata backups to this saved network destination. Android may delay work; a network connection does not guarantee NAS reachability. At the cap, automatic backups stop without deleting any files.")
            .setView(fields).setPositiveButton("Enable / save") { _, _ ->
                val h = hours[interval.selectedItemPosition]; val c = caps[cap.selectedItemPosition]; val w = wifi.isChecked
                work("Saving preferences…", { sync.configureNas(h, c, w) }) { reload() }
            }.setNegativeButton("Cancel") { _, _ -> reload() }.setOnCancelListener { reload() })
    }

    private fun choose(entries: List<VaultArchiveEntry>) {
        if (entries.isEmpty()) {
            show(AlertDialog.Builder(activity).setTitle("No backups found")
                .setPositiveButton("Back") { _, _ -> reload() })
            return
        }
        val labels = entries.map {
            (if (it.createdMillis > 0) DateFormat.getDateTimeInstance().format(Date(it.createdMillis)) else "Date unavailable") +
                " · " + String.format(java.util.Locale.US, "%.2f MiB", it.encryptedBytes / 1048576.0) + "\n" + it.archiveId
        }.toTypedArray()
        show(AlertDialog.Builder(activity).setTitle("Select exact NAS archive")
            .setItems(labels) { _, i ->
                val entry = entries[i]
                work("Validating selected archive…", { sync.previewNas(entry) }) { preview ->
                    val builder = AlertDialog.Builder(activity).setTitle(if (preview.canRestore) "Review recovery" else "Recovery blocked")
                        .setMessage(preview.description + "\n\nArchive: ${entry.archiveId}")
                        .setNegativeButton("Back") { _, _ -> choose(entries) }.setOnCancelListener { choose(entries) }
                    if (preview.canRestore) builder.setPositiveButton("Recover") { _, _ ->
                        work("Rechecking and recovering selected backup…", { sync.recoverNas(entry, preview) }) {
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
    fun destroy() { active = false; state = null; dialog?.dismiss(); dialog = null }
}
