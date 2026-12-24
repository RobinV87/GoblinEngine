# GoblinSync S4A/B — Google Drive archive pilot

## Alpha.4 — Standard vault (no recovery key)

Standard Drive backups are now the primary action after Google authorization. Confirm the account and disclosure, then upload or select a standard archive and confirm recovery without entering any code. Standard files contain the portable snapshot in plaintext after a 32-byte SHA-256 checksum bound to app ID and archive UUID. Google and anyone with file access can read the contents (including private notes/history); do not share these files. The checksum detects accidental damage and identity mixups, not malicious edits by someone with write access. App schema validation, safe merge and local recovery safeguards still apply. Drive uses HTTPS and its own storage encryption/access controls.

Optional encrypted backups remain under More → Create encrypted backup. Older encrypted files retain their exact format and require their original recovery key. Recovery lists label each format; standard mode is never a fallback for failed encrypted recovery. No files are rewritten or converted. Existing self-hosted vaults remain encrypted with unchanged credentials and schedules. The same OAuth project, package registrations and drive.file scope work for alpha.4; no new Google configuration is necessary. Upgrade consumers to 0.4.0-alpha.4 after publication. Manual foreground operations only; Google may require renewed authorization. No automatic scheduling, destructive overwrite, retention cleanup or full publication-file sync.

The alpha.3 pilot description below describes the original encrypted mode; alpha.4 extends rather than replaces it.


This release adds an optional Google Drive archive provider alongside the existing self-hosted revision-based vault. It does not replace the server or change its checkpoint, credentials, schedule, or protocol. The new ArchiveStore interface is intentionally separate from SyncTransport: Drive does not implement the server's atomic compare-and-swap revision contract.

## Developer setup (one Google Cloud project)

1. In Google Cloud Console create/select a project for the Goblin ecosystem. Enable Google Drive API.
2. Configure Google Auth Platform branding, audience and data access. For external testing add the actual test users. Request only https://www.googleapis.com/auth/drive.file for this feature.
3. Create Android OAuth client credentials for each actual application ID and its signing certificate SHA-1 fingerprint. Use the existing signed distribution certificates, not a random new keystore. Register separate debug/isolated pilot clients only if needed. Example consumer IDs: com.bookgoblin and online.goblin.reader. The engine is a library, not the OAuth Android package.
4. Obtain fingerprints from the trusted signing certificate or signed APK using Android SDK apksigner verify --print-certs. Do not upload the keystore or private signing key. Do not embed client secrets or refresh tokens.
5. Check Google Auth Platform requirements for production publishing, branding verification and distribution of Android OAuth clients. Testing-mode authorization is not general public access. See official Android authorization documentation and Drive API scopes:
   - https://developer.android.com/identity/authorization
   - https://developers.google.com/workspace/drive/api/guides/api-specific-auth
   - https://developers.google.com/workspace/drive/api/guides/manage-uploads

No Firebase, developer-hosted OAuth token exchange, API key entry or developer project is required from end users. Google Play services and an eligible Google account are required for the Drive option. Self-hosted backup remains available without signing into Google.

## User flow (manual pilot)

Upgrade the consuming app's engine dependency to 0.4.0-alpha.3 and rebuild it. Open its existing GoblinSync settings screen, tap Google Drive vault, authorize file access, and verify the displayed account. Select Back up, enter the same canonical recovery key twice, or generate one and record it offline. Each successful upload creates a unique encrypted file in My Drive. You may organize files yourself; the pilot does not create a shared folder. Recovery lists only archives accessible to this app via drive.file, displays their creation times and sizes, and requires selection of an exact object plus its recovery key.

Use the same Google account and correctly registered application/OAuth project when reinstalling. The API scope is per-file and app-specific: discoverability after reinstallation, after moving files, and between different application OAuth clients must be tested. Do not assume one app can read another app's archives. Keep independent portable backups until recovery has been demonstrated. A Google account alone cannot recover the encryption key.

## Data and security

- AES-256-GCM using the existing snapshot envelope, with a domain-separated HMAC-SHA256 derived key binding each archive to app ID and random archive UUID. Wrong keys, changed bytes and swapped archive identities fail authentication before any app merge.
- No plaintext snapshot, access token or recovery key is uploaded as metadata. Google sees filenames, app identity, timestamps and encrypted sizes. Tokens and entered keys are session-memory-only, not persisted in preferences, WorkManager, intents or logs by GoblinSync. Google Play services manages its own authorization state.
- HTTPS only, fixed Google API hosts, redirects disabled, bounded response sizes and listings. Resumable upload protocol begins a create-only upload session; the foreground pilot sends one media PUT rather than implementing chunk resume. An interrupted or uncertain upload may have succeeded; re-open the list to check before trying again.
- Archives are independently encrypted, never overwritten or deleted by the engine. A retry may produce another archive. User or external Drive clients can still rename, change, delete or move files. Metadata chronology is not cryptographic proof of freshness. Google Drive is not an immutable object store.
- Recover requires explicit approval and invokes the consumer's validated app adapter, serialized with self-hosted operations. Conflicts are rejected or merged according to the existing adapter. Server revision checkpoints are unchanged; after Drive recovery the next server backup may encounter a conflict.
- Limit: 32 MiB plaintext per archive, maximum 500 accessible archives per app listing; no automatic retention/pruning. BookGoblin covers count against the limit, GoblinReader remains metadata-only. No background Drive jobs, automatic replication, shared cross-app credentials, account-switch UI, per-vault recovery kit, or true bidirectional Drive synchronization yet.

## Acceptance

- CI must compile and test both core and Android artifacts; no Google credentials are needed in CI for the core archive tests.
- On a signed test build, authorize the limited scope; check the account shown; upload one small snapshot and verify Drive receives only ciphertext. Reinstall on a disposable device, authorize the same account, list and restore the exact archive with the saved key. Wrong key, cancelled authorization, tampered archive, network interruption, no Play services and expired token must fail safely.
- Test both BookGoblin and GoblinReader adapters, same-app recovery across devices and independence from the existing server configuration. Confirm scope/visibility on real devices before advertising Drive recovery.
- Before public rollout, resolve OAuth production requirements and implement dependable account selection, token refresh/re-consent, background scheduling, archive management and provider-specific conflict handling.
