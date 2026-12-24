# GoblinSync S1 (experimental)

GoblinSync is part of GoblinEngine, not a separate mandatory Android app. The core Kotlin client can be used by each Android/JVM app; the optional server and reference Python desktop client live in sync/. Each app retains its private schema and existing backup/restore mechanisms.

## Deploy locally

On the computer/server, after merging the pilot:

```bash
git clone https://github.com/RobinV87/GoblinEngine.git
cd GoblinEngine/sync
umask 077
printf 'GOBLINSYNC_TOKEN=%s\n' "$(openssl rand -hex 32)" > .env
docker compose up -d --build
```

The port is published only on the server's loopback interface. For a workstation connect using an SSH tunnel, or deploy behind your own HTTPS reverse proxy with a trusted certificate. Do not expose the plaintext HTTP listener directly to a network. Do not use this pilot on the public Internet until the security and load review is complete. Enforce request size, timeouts and rate limits at the reverse proxy. The pilot supports one trusted household vault with a shared random access token, not per-device or per-user ACLs. The named Docker volume contains ciphertext and revision history; retain a consistent offline SQLite backup of it (stop service first or use SQLite backup API). Do not run compose down -v unless intentionally deleting the vault.

## Desktop recovery pilot

```bash
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
# Load access token without printing it.
set -a
source .env
set +a
python client.py keygen
python client.py push bookgoblin /path/to/portable-backup.zip --parent 0
python client.py apps
python client.py history bookgoblin
python client.py pull bookgoblin recovered.zip
```

Use a new app export, not a live SQLite database. Import recovered.zip with the app's normal restore interface. On a replacement device use the same recovery key and access token, and retrieve the newest valid revision. The key is a random 256-bit secret, not a password. Keep a separate offline copy of the key and token; the server cannot reset a lost key. Do not put these in Git or logs. For a remote server specify --server https://your-server before the subcommand. The --key-file option selects the local key path. Do not reuse the same recovery key across unrelated vaults.

For subsequent updates use the revision of the snapshot you actually based your changes on as --parent. On HTTP 409, retrieve the current remote snapshot and reconcile using the app's existing merge rules before uploading a new revision. Never simply change --parent to bypass the conflict. Old revisions are downloadable via --revision. No automatic deletion or pruning occurs; quota exhaustion fails safely.

## Kotlin integration

```kotlin
val client = SnapshotClient(endpoint, accessToken)
val key = SnapshotEnvelope.decodeRecoveryKey(recoveryKey)
val revision = client.push("bookgoblin", expectedParent, key, portableBackupBytes)
val remote = client.pull("bookgoblin", key, minimumLatestRevision = rememberedRevision)
// Validate remote.plaintext using the app-specific backup validator.
// Stage and explicitly merge or restore before recording remote.revision.
```

Classes are in com.goblinengine.sync. These are blocking calls: use a worker dispatcher on Android, and keep the recovery key protected by Android Keystore or a user-controlled recovery mechanism. Apps must maintain their own durable last-applied revision, consistent exports, app-specific restore and conflict handling. No automatic access to another app's sandbox.

## Protocol v1

- GET /v1/apps: authenticated app/revision list.
- GET /v1/apps/{app}/snapshots: history metadata.
- POST /v1/apps/{app}/snapshots with Authorization: Bearer token and X-Goblin-Parent: N; server appends only if latest revision is N. Initial parent is zero.
- GET /v1/apps/{app}/snapshots/latest or /{revision}: encrypted bytes plus X-Goblin-Revision. HTTPS except loopback. Redirects rejected by clients.
- Envelope: ASCII GS01 (4 bytes), random 12-byte nonce, AES-256-GCM ciphertext including 16-byte tag. Authenticated associated data is UTF-8 "goblinsync:v1", LF, app identifier, LF, decimal parent revision. Recovery key is canonical unpadded URL-safe base64 of 32 random bytes.
- Limit 32 MiB plaintext per snapshot; default 512 MiB total ciphertext, max 10,000 retained revisions. App IDs, timing, sizes and revision metadata are visible to the server. No content plaintext or key sent to server. Server validates envelope framing, not authentication tag. Client authenticates before exposing plaintext.

A malicious server can withhold snapshots, return an old revision to a fresh device, or cause a denial of service; remembered minimum revisions detect simple rollback, but no global consistency proof exists. Access tokens authorize the whole vault; rotate the token if compromised. No per-device revocation, key rotation, independent account isolation, background scheduling, automatic merges, chunked asset transfer, Android manager UI or SAF/WebDAV storage adapter in S1. Snapshot size and available bandwidth determine recovery time. This is a pilot, not a guaranteed two-minute phone restore.

## Next milestones

- S2: durable Android sync adapter, encrypted local credentials, WorkManager, status and recovery screen; app-specific staging and conflict handling.
- S3: BookGoblin and GoblinReader integration and clean-install restoration tests, then other apps.
- S4: incremental record and asset transfer, resumable large file recovery, optional storage backends, desktop usability, device revocation and key management.
- Security review and real-device recovery benchmark before production use.

## S2 Android infrastructure

See [Android integration, scheduling and recovery](goblinsync-android.md). S2 adds a HEAD revision probe; update the server image before using the Android runtime. The S1 desktop pilot remains compatible.

## S4A/B — Optional Google Drive vault

See [Google Drive archive pilot](goblinsync-drive.md). Manual create-only encrypted archives are separate from transactional server revisions. No automatic Drive sync or replication yet.
