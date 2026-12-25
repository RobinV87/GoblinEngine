# GoblinSync S2 — shared Android infrastructure

S2 adds a native settings activity, Android Keystore-protected vault credentials and revision checkpoint, explicit backup/recovery runtime and optional WorkManager scheduling. It does not activate sync in any existing Goblin app. Existing app databases and backup formats remain unchanged.

## App integration (S3)

Implement GoblinSyncHost on the consumer Application:

```kotlin
class MyApp : Application(), GoblinSyncHost {
    override val syncAppId = "bookgoblin"
    override fun syncAdapter(): SyncAdapter = MyPortableBackupAdapter(this)
}
```

The example is illustrative: MyPortableBackupAdapter must be implemented by the consuming app, not copied from another app. Register the Application in the consumer manifest (or add the interface to an existing Application). Launch the non-exported shared screen with startActivity(GoblinSync.settingsIntent(context)). From app startup, on a worker dispatcher, call GoblinSync(context).enqueueOnLaunch(). Sync runtime methods are blocking and must not run on the UI thread.

The app adapter must:
- Export a consistent, bounded portable snapshot up to 32 MiB. Prefer deterministic bytes for unchanged content; ZIP timestamps or other volatile metadata can otherwise create redundant revisions.
- Validate the received snapshot's app identity, version, paths, integrity and record references before applying it.
- Merge or reject: preserve unsynced local data and tombstones; make a safety snapshot; commit atomically or roll back. Never blindly replace a live database. Repeated recovery must be idempotent.
- Coordinate normal app writes with snapshot/restore; support cold startup from WorkManager with no Activity. Only one app process may run sync.
- Refresh the app's caches/UI after a successful recovery.
- Avoid including raw credentials or unrelated private files in exported snapshots.

## Behavior

- Configure a reachable HTTPS endpoint, token and recovery key. Only loopback HTTP is permitted by the core client; Android network security policy may also block loopback. Connecting checks the server and authenticates an existing snapshot, without uploading or restoring.
- The user must retain an offline copy of the recovery key and access token. Android Keystore protects credentials and checkpoint in app-private noBackupFilesDir. The key is not recoverable from a lost phone. Disconnect removes local sync configuration/checkpoint; it does not delete vault snapshots or app data.
- Automatic backups are OFF by default. Periodic WorkManager scheduling (1–24 hours; default 6) is inexact and may be delayed by Android. Unmetered-only (usually Wi-Fi), charging-only and on-launch scheduling are available. Launch scheduling requires both automatic and on-launch options. The WorkManager payload contains no secrets or snapshot bytes. Temporary network/HTTP failures retry with exponential backoff; quota/authentication/protocol failures stop that attempt.
- Manual backup can run regardless of configured network/charging constraints. Foreground operations and background workers serialize within the app process. Disabling/disconnecting stops future jobs; an already running upload may finish before the setting change acquires the lock.
- The coordinator probes the server revision before uploading. It will not overwrite a remote advance, even if the device's last snapshot is unchanged. Byte-identical authenticated remote content can safely reconcile a lost acknowledgement. Different content requires explicit recovery/merge. No background worker calls the restore method.
- Check server to see the last remote revision. Recover latest asks for approval of that exact revision. If another device has advanced it before the check, the request stops rather than adopting the new revision. A concurrent upload after the check is detected by the next backup. App-specific merge is the actual authority on compatibility and local preservation; engine cannot guarantee it without a tested adapter.
- Checkpoints are persisted atomically and read back. Device loss before a successful backup, app merge failure, or process termination between a restore and checkpoint commit can still leave an older checkpoint. The next sync stops on conflict; repeat recovery must be safe.

## Server upgrade

Rebuild the self-hosted Docker image from S2, preserving the existing named volume. An authenticated HEAD /v1/apps/{app}/snapshots/latest returns X-Goblin-Revision with 200 for a snapshot or 404 and revision 0 for an empty app. S1 GET/POST remain compatible. Older servers without HEAD are not compatible with the S2 Android client. No vault schema migration is required.

## Limits

This is whole-snapshot backup, not live record-level multi-device sync. A recovery key is shared per vault; a new app namespace without a prior snapshot cannot independently verify it against another namespace. Server metadata and availability/rollback limits from S1 remain. No automatic cross-app pairing, device revocation, per-device ACLs, QR recovery kit, separate file storage adapter, incremental large assets, or app-specific integration yet. A physical phone replacement drill and security review are required before relying on GoblinSync as the only backup.

## Tests

Core tests cover stale revisions, unchanged snapshots, lost acknowledgements, explicit recovery approval, rejection and rollback detection. Python integration tests cover authenticated HEAD and existing encrypted push/pull. Android instrumentation exercises Keystore encryption, persistence, tamper rejection and disconnection. WorkManager execution and app-specific restore behavior must still be verified during consumer integration.

## Engine 0.4.0-alpha.6 — Local Hoard

GoblinSync settings → Local backup is independent of Google Drive and self-hosted vaults. Select a dedicated directory via Android ACTION_OPEN_DOCUMENT_TREE with persisted read/write access. Device, mounted SD and USB storage can work offline. The document picker requests local-only providers, but actual availability, rename semantics, size reporting and permissions depend on the Android provider. No broad storage permission, Google authorization, API token, or recovery key is needed. The chosen URI, consent, schedule, cap and last verified status are kept in an app-private AtomicFile outside portable snapshots. Selecting a new folder disables scheduling until consent is renewed; disconnect stops jobs and releases the active folder grant without deleting files.

Manual and opt-in periodic metadata backups use the existing standard archive checksum and preview protocol. New files are named GoblinSync-APP-UUID.gsvplain; provider names and direct-child IDs are checked before writing; bytes are read back before verified status is recorded. Incomplete writes can leave files; no automatic deletion, overwrite or pruning. Daily / three-day / weekly WorkManager jobs require storage-not-low, not network connectivity. The 30/90/180 cap counts recognizable app archive files, including incomplete ones. Manual backup remains independent of the automatic cap. Android scheduling is best effort. Missing permission, unmounted media or low storage may prevent backup; reselect the folder and verify. Keep copies off-device. Standard backups are readable to anyone with folder access; no encryption in this provider.

Recover by selecting the same folder (on another installation, re-grant access), choosing the exact archive, reviewing the app-specific preflight and explicitly confirming. Recovery checks the previewed content hash and invokes the consumer's validated merge again. No background recovery. Existing encrypted Drive/self-hosted and standard Drive formats remain unchanged. Current local archive transport is metadata-only, max 32 MiB. Full library ZIPs remain consumer-owned. Do not equate SAF with native SMB/WebDAV backup; dedicated network destinations are a later phase.

Acceptance: signed consumer build, airplane mode, persisted folder grant after restart, mounted SD/USB if available, missing grant, unmounted storage, cap, read-back failure, disable, same-folder reauthorization on a disposable device, preview/cancel/restore, cloud and server independence. Test policies in CI; actual DocumentsProvider/WorkManager behavior must be checked on physical devices before stable rollout.
