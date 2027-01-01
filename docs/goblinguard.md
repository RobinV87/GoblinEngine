# GoblinGuard — Phase 1

Shared, opt-in security primitives for the Goblin ecosystem. This is not a scanner, antivirus, or proof of application security. Existing apps are unchanged until they integrate the engine.

## Trust boundaries

- Privileged companion requests must authenticate the framework caller package and the official current APK signing certificate. A package name alone is insufficient. Supply the trusted SHA-256 pin from independently verified release metadata at build time; never from an incoming request. Missing or invalid pins fail closed.
- Providers must pass callingPackage and Binder.getCallingUid() before switching threads or clearing identity. Activities requesting results must pass Activity.callingPackage. Public navigation may remain public only if it cannot expose private data or modify state without consent.
- Android 26 uses GET_SIGNATURES; Android 28+ uses current apkContentsSigners. This version deliberately rejects multiple signers and does not silently trust old signing history. Plan explicit pin changes before certificate rotation. Declare required package visibility in the app manifest.
- HTTPS only by default. Keep platform certificate and hostname validation intact. Never install a trust-all manager. If a user explicitly approves HTTP for a home-lab endpoint, persist only that exact approved origin with the connection settings; warn that credentials and contents may be intercepted. Revoke approval when the origin changes. The engine does not assert that a hostname is private or prevent DNS rebinding.
- Use EndpointPolicy before each HTTP request and disable automatic redirects for credential-bearing requests. Resolve Location, validate each hop, apply a finite redirect limit and never forward authorization across origins. The policy does not intercept requests or change manifest network configuration. SMB is separate: require secure dialect/signing, and use encryption or trusted LAN/VPN as appropriate.
- Reuse existing Android Keystore credential storage. No replacement keys, backup-format changes, new permissions, telemetry, or migration of data are introduced.

## Adoption sequence

1. GoblinReader: replace package-only checks in BridgeProgressProvider and BridgeMatchActivity, consolidate Codex verification, and test counterfeit-package rejection. Retain the existing user-consent boundaries.
2. BookGoblin: consolidate ReaderBridge and catalogue checks with the same trusted-peer policy.
3. Reader network clients: validate Kavita URLs and redirects, make HTTP opt-in per origin, test local NAS/SMB compatibility, and review Android manifest configuration. Do not globally disable local connectivity without a migration and explicit warning.
4. Other Goblin apps: audit exported components, updater, backups and imports before integration.
5. Subsequent phases: bounded hostile-input parsing, dependency and secret scanning, backup/privacy review, dynamic APK testing and release gates.

## Verification

Run the existing Engine CI (JVM, Android unit/lint and API 26/36 instrumentation). New tests exercise signer mismatch, missing pin, malformed URL, downgrade, cross-origin redirect and cleartext origin isolation. Device tests validate installed signer lookup and negative caller identity checks. An end-to-end counterfeit companion APK test is still required during app adoption. Do not claim that existing APKs are hardened by publishing this library alone.
